package com.osagent.backend.service;
import com.osagent.backend.common.Jsons;
import com.osagent.backend.common.Trace;
import com.osagent.backend.db.Db;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.stream.Collectors;
@Service
public class AuditService {
  private final Db db; public AuditService(Db db){this.db=db;}
  public void log(Long actor,String action,String type,Object id,Object detail){ log(actor,action,type,id,detail,"低"); }
  public void log(Long actor,String action,String type,Object id,Object detail,String riskLevel){ db.jdbc().update("insert into audit_logs(trace_id,actor_id,action,resource_type,resource_id,risk_level,detail_json) values(?,?,?,?,?,?,?)", Trace.traceId(), actor, action, type, String.valueOf(id), riskLevel!=null?riskLevel:"低", Jsons.toJson(detail)); }
  public List<Map<String,Object>> list(String action){ 
    List<Map<String,Object>> raw = action==null||action.isBlank()?db.list("select * from audit_logs order by id desc limit 200"):db.list("select * from audit_logs where action like ? order by id desc limit 200","%"+action+"%");
    return raw.stream().map(r -> {
      Map<String,Object> m = new LinkedHashMap<>();
      m.put("time", r.get("created_at") != null ? r.get("created_at").toString() : "");
      m.put("session", r.get("trace_id") != null ? r.get("trace_id").toString() : "");
      m.put("node", r.get("ip") != null ? r.get("ip").toString() : "localhost");
      m.put("user", r.get("actor_id") != null ? r.get("actor_id").toString() : "admin");
      m.put("type", mapActionType(r.get("action") != null ? r.get("action").toString() : ""));
      m.put("object", r.get("resource_type") != null ? r.get("resource_type").toString() + " #" + (r.get("resource_id") != null ? r.get("resource_id").toString() : "") : "");
      m.put("risk", r.get("risk_level") != null ? r.get("risk_level").toString() : "低");
      m.put("result", "成功");
      m.put("cost", "0ms");
      return m;
    }).collect(Collectors.toList());
  }
  private String mapActionType(String action) {
    if (action == null || action.isBlank()) return "未知";
    if (action.contains("approval") || action.contains("审批")) return action.contains("reject") || action.contains("驳回") ? "审批驳回" : "审批通过";
    if (action.equals("run.cancel") || action.contains("block") || action.contains("reject") || action.contains("拦截")) return "安全拦截";
    if (action.contains("login") || action.contains("登录")) return "登录";
    if (action.equals("session.create") || action.equals("session.delete") || action.contains("config") || action.contains("配置")) return "配置变更";
    if (action.startsWith("agent.message.send")) return "工具调用";
    return "工具调用";
  }
}
