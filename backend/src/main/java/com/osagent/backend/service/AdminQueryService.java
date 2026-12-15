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
  private final LegacyNodeBinding binding;
  private final ExecutorClient executor;
  public AdminQueryService(Db db, NodeMetricsService metrics, LegacyNodeBinding binding, ExecutorClient executor) {
    this.db = db;
    this.metrics = metrics;
    this.binding = binding;
    this.executor = executor;
  }
  public Map<String,Object> dashboard(){ Map<String,Object> m=new LinkedHashMap<>(); m.put("nodes",db.one("select count(*) c from nodes").get("c")); m.put("runs",db.one("select count(*) c from agent_runs").get("c")); m.put("pendingApprovals",db.one("select count(*) c from approval_orders where status='PENDING'").get("c")); m.put("blocked",db.one("select count(*) c from agent_runs where status='BLOCKED'").get("c")); m.put("risk",db.list("select risk_level,count(*) cnt from safety_decisions group by risk_level")); try{ m.put("alerts",metrics.getAlerts()); }catch(Exception e){ log.warn("获取告警数据失败: {}", e.getMessage()); m.put("alerts",List.of()); } return m; }
  private List<Map<String,Object>> cachedNodes = List.of();
  private long nodesCacheAt = 0L;
  private static final long NODES_CACHE_TTL_MS = 10_000L;
  public List<Map<String,Object>> nodes(){
    // 10 秒缓存：避免每次页面加载都实时采集节点指标（/proc 采样 + DB 写入较慢）
    long now = System.currentTimeMillis();
    if (!cachedNodes.isEmpty() && now - nodesCacheAt < NODES_CACHE_TTL_MS) return cachedNodes;
    var nodes = db.list("select * from nodes order by id");
    long bound = binding.id();
    for (var node : nodes) {
      long id = ((Number)node.get("id")).longValue();
      node.put("managed", id == bound);
      node.put("metricsSource", "UNAVAILABLE");
      if (id != bound) {
        node.put("status", "UNMANAGED");
        continue;
      }
      if (binding.localMetricsAvailable()) {
        try {
          node.putAll(metrics.collectMetricsForNode(id));
          node.put("metricsSource", "LOCAL_HOST");
        } catch (RuntimeException e) {
          log.warn("无法读取单节点系统指标，nodeId={}", id);
        }
      }
    }
    cachedNodes = nodes;
    nodesCacheAt = now;
    return nodes;
  }

  public Map<String,Object> testNode(Long id) {
    binding.requireManaged(id);
    long start = System.nanoTime();
    Map<String,Object> probe = executor.getSandboxStatus();
    boolean reachable = probe.containsKey("sandboxMode") && !probe.containsKey("error");
    long elapsed = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    db.update("update nodes set status=? where id=?", reachable ? "ONLINE" : "OFFLINE", id);
    nodesCacheAt = 0;
    return Map.of("nodeId",id,"status",reachable ? "OK" : "OFFLINE",
        "latencyMs",elapsed,"executor",reachable ? "reachable" : "unreachable");
  }
  public Map<String,Object> createNode(Map<String,Object> node){
    throw new IllegalStateException("旧工作台仅支持单节点，新增节点请在新版工作台配置 MCP 服务");
  }
  public void deleteNode(Long id) {
    if (id == binding.id()) throw new IllegalStateException("不能删除旧工作台绑定的唯一执行节点");
    db.delete("DELETE FROM nodes WHERE id=?", id);
    nodesCacheAt = 0;
  }
  public List<Map<String,Object>> policies(){ return db.list("select * from safety_policies order by id"); }
  public List<Map<String,Object>> settings(){ return db.list("select * from system_settings order by setting_key"); }
}
