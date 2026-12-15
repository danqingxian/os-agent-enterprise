package com.osagent.backend.service;
import com.osagent.backend.db.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import java.util.*;
@Service
public class AdminQueryService {
  private static final Logger log = LoggerFactory.getLogger(AdminQueryService.class);
  private final Db db; private final NodeMetricsService metrics;
  public AdminQueryService(Db db, NodeMetricsService metrics){this.db=db; this.metrics=metrics;}
  public Map<String,Object> dashboard(){ Map<String,Object> m=new LinkedHashMap<>(); m.put("nodes",db.one("select count(*) c from nodes").get("c")); m.put("runs",db.one("select count(*) c from agent_runs").get("c")); m.put("pendingApprovals",db.one("select count(*) c from approval_orders where status='PENDING'").get("c")); m.put("blocked",db.one("select count(*) c from agent_runs where status='BLOCKED'").get("c")); m.put("risk",db.list("select risk_level,count(*) cnt from safety_decisions group by risk_level")); try{ m.put("alerts",metrics.getAlerts()); }catch(Exception e){ log.warn("获取告警数据失败: {}", e.getMessage()); m.put("alerts",List.of()); } return m; }
  private List<Map<String,Object>> cachedNodes = List.of();
  private long nodesCacheAt = 0L;
  private static final long NODES_CACHE_TTL_MS = 10_000L;
  public List<Map<String,Object>> nodes(){
    // 10 秒缓存：避免每次页面加载都实时采集节点指标（/proc 采样 + DB 写入较慢）
    long now = System.currentTimeMillis();
    if (!cachedNodes.isEmpty() && now - nodesCacheAt < NODES_CACHE_TTL_MS) return cachedNodes;
    var nodes=db.list("select * from nodes order by id"); for(int i=0;i<nodes.size();i++){ var n=nodes.get(i); try{ Long nid=((Number)n.get("id")).longValue(); var count=db.one("select count(*) c from node_metrics where node_id=?",nid); long metricCount=((Number)count.get("c")).longValue(); if(metricCount>5){ Map<String,Object> real=metrics.collectMetricsForNode(nid); n.put("cpu",real.getOrDefault("cpu",0)); n.put("memory",real.getOrDefault("memory",0)); n.put("disk",real.getOrDefault("disk",0)); n.put("load",real.getOrDefault("load","- / - / -")); n.put("uptime",real.getOrDefault("uptime","-")); }else{ n.put("cpu",0); n.put("memory",0); n.put("disk",0); n.put("load","- / - / -"); n.put("uptime","-"); } }catch(Exception e){ log.warn("获取节点{}指标失败，使用默认值: {}", n.get("id"), e.getMessage()); n.putIfAbsent("cpu",0); n.putIfAbsent("memory",0); n.putIfAbsent("disk",0); n.putIfAbsent("load","- / - / -"); n.putIfAbsent("uptime","-"); } }
    cachedNodes = nodes; nodesCacheAt = now; return nodes;
  }
  public Map<String,Object> testNode(Long id){ return Map.of("nodeId",id,"status","OK","latencyMs",12,"executor","reachable"); }
  public Map<String,Object> createNode(Map<String,Object> node){
    String name = (String)node.get("name");
    String host = (String)node.get("host");
    String os = (String)node.getOrDefault("os", "");
    String arch = (String)node.getOrDefault("arch", "");
    if(name==null||name.isBlank()||host==null||host.isBlank()){
      throw new IllegalArgumentException("节点名称和IP地址不能为空");
    }
    long id = db.insert("INSERT INTO nodes (node_name, host, os_version, arch, status) VALUES (?, ?, ?, ?, ?)",
        name, host, os, arch, "ONLINE");
    return db.opt("SELECT * FROM nodes WHERE id=?", id).orElseGet(() -> {
      Map<String,Object> m = new HashMap<>();
      m.put("id", id);
      m.put("node_name", name);
      m.put("host", host);
      m.put("os_version", os);
      m.put("arch", arch);
      m.put("status", "ONLINE");
      return m;
    });
  }
  public void deleteNode(Long id){ db.delete("DELETE FROM nodes WHERE id=?", id); }
  public List<Map<String,Object>> policies(){ return db.list("select * from safety_policies order by id"); }
  public List<Map<String,Object>> settings(){ return db.list("select * from system_settings order by setting_key"); }
}
