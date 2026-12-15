package com.osagent.backend.service;
import com.osagent.backend.common.Hashing;
import com.osagent.backend.common.Jsons;
import com.osagent.backend.db.Db;
import com.osagent.backend.security.SecurityUtil;
import org.springframework.stereotype.Service;
import java.util.*;
@Service
public class ApprovalService {
 private final Db db; private final AgentService agent; private final ExecutionTokenService tokens;
 public ApprovalService(Db db,AgentService agent,ExecutionTokenService tokens){
   this.db=db;this.agent=agent;this.tokens=tokens;
 }

 /** 审批列表 — JOIN agent_runs/nodes/sessions/users 返回完整字段；支持按任务(runId)过滤 */
 public List<Map<String,Object>> list(String status, Long runId){
   String sql = """
     select ao.*, r.session_id, n.node_name, n.host as node_host,
       u.username as requester_name, u.display_name as requester_display,
       s.title as session_title
     from approval_orders ao
     left join agent_runs r on ao.run_id = r.id
     left join nodes n on r.node_id = n.id
     left join users u on ao.requester_id = u.id
     left join agent_sessions s on r.session_id = s.id
     """;
   List<Object> params = new ArrayList<>();
   List<String> cond = new ArrayList<>();
   if (status != null) { cond.add("ao.status = ?"); params.add(status); }
   if (runId != null) { cond.add("ao.run_id = ?"); params.add(runId); }
   String where = cond.isEmpty() ? "" : " where " + String.join(" and ", cond);
   List<Map<String,Object>> rows = db.list(sql + where + " order by ao.id desc limit 200", params.toArray());
   List<Map<String,Object>> result = new ArrayList<>();
   for (Map<String,Object> a : rows) {
     Map<String,Object> m = new LinkedHashMap<>(a);
     // 前端展示字段映射：type/risk/impact/status（中文）
     m.put("type", a.get("title"));
     m.put("risk", riskCn(String.valueOf(a.getOrDefault("risk_level",""))));
     m.put("impact", buildImpact(a));
     m.put("status", statusCn(String.valueOf(a.getOrDefault("status",""))));
     result.add(m);
   }
   return result;
 }

 private String riskCn(String r){
   return switch (r) {
     case "CRITICAL" -> "严重"; case "HIGH" -> "高"; case "MEDIUM" -> "中";
     case "LOW" -> "低"; default -> r;
   };
 }
 private String statusCn(String s){
   return switch (s) {
     case "PENDING" -> "待审批"; case "APPROVED" -> "已批准"; case "REJECTED" -> "已驳回";
     case "EXPIRED" -> "已过期"; case "CANCELLED" -> "已取消"; default -> s;
   };
 }
 /** 影响摘要：从计划步骤中提取变更类工具及目标 */
 private String buildImpact(Map<String,Object> a){
   try {
     Object planJson = a.get("plan_json");
     if (planJson == null) return "";
     Map<String,Object> plan = Jsons.map(String.valueOf(planJson));
     Object stepsObj = plan.get("steps");
     if (!(stepsObj instanceof List<?> steps)) return "";
     List<String> ops = new ArrayList<>();
     for (Object o : steps) {
       if (!(o instanceof Map<?,?> st)) continue;
       Object toolObj = st.get("tool");
        String tool = toolObj == null ? "" : String.valueOf(toolObj);
       Object argsObj = st.get("args");
       String target = "";
       if (argsObj instanceof Map<?,?> am) {
         Object p = am.get("path");
         if (p == null) p = am.get("serviceName");
         if (p == null) p = am.get("pkg");
         if (p != null) target = " " + p;
       }
       if (!tool.isBlank()) ops.add(tool.replace("os.","") + target);
     }
     return String.join("；", ops);
   } catch (Exception e) {
     return "";
   }
 }

 public Map<String,Object> approve(Long id, String comment) {
   return decide(id, comment, true);
 }

 public Map<String,Object> reject(Long id, String comment) {
   return decide(id, comment, false);
 }

 private Map<String,Object> decide(Long id, String comment, boolean approve) {
   if (!SecurityUtil.hasPerm(approve ? "approval:approve" : "approval:reject")) {
     throw new SecurityException("当前账号无审批操作权限");
   }
   Map<String,Object> order = db.one("select a.*, r.session_id from approval_orders a "
       + "join agent_runs r on r.id=a.run_id where a.id=?", id);
   if (!"PENDING".equals(order.get("status"))) return unchanged(id);
   Long runId = ((Number) order.get("run_id")).longValue();
   String token = approve ? tokens.issue(runId, id) : null;
   String result = approve ? "APPROVED" : "REJECTED";
   // The database arbitrates duplicate clicks and concurrent decisions. Only the winner resumes a run.
   int changed = db.update("update approval_orders set status=?, approver_id=?, comment=?, "
       + "execution_token_hash=?, decided_at=current_timestamp where id=? and status='PENDING' "
       + "and (expires_at is null or expires_at>current_timestamp) "
       + "and exists (select 1 from agent_runs r where r.id=approval_orders.run_id "
       + "and r.status not in ('CANCELLED','BLOCKED','FAILED','SUCCESS'))",
       result, SecurityUtil.userId(), comment, approve ? Hashing.sha256(token) : null, id);
   if (changed != 1) {
     int closed = db.update("update approval_orders set status=case when expires_at<=current_timestamp "
         + "then 'EXPIRED' else 'CANCELLED' end, decided_at=current_timestamp where id=? and status='PENDING'", id);
     if (closed == 1 && !agent.resolveApproval(id, false, null)) {
       agent.finalizeRejection(runId, "审批已过期或任务已终止");
     }
     return unchanged(id);
   }
   if (!agent.resolveApproval(id, approve, token)) {
     if (!approve) {
       agent.finalizeRejection(runId, comment);
     } else if (Jsons.map(String.valueOf(order.get("plan_json"))).get("steps") instanceof List<?> steps
             && !steps.isEmpty()) {
       agent.executeAfterApproval(runId, token, id);
     } else {
       // A ReAct step has no resumable plan after a restart. Never reinterpret it as a normal run.
       agent.invalidateApproval(id, runId, ((Number) order.get("session_id")).longValue(),
           "审批对应的执行上下文已失效，请重新发起任务");
       return Map.of("approvalId", id, "status", "CANCELLED");
     }
   }
   return Map.of("approvalId", id, "status", result);
 }

 private Map<String,Object> unchanged(Long id) {
   return Map.of("approvalId", id, "status", db.one("select status from approval_orders where id=?", id).get("status"),
       "alreadyDecided", true);
 }
}
