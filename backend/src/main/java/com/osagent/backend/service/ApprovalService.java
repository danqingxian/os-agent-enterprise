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

 public Map<String,Object> approve(Long id,String comment){
   Map<String,Object> a=db.one("select * from approval_orders where id=?",id);
   if (a == null) throw new RuntimeException("审批单不存在: " + id);
   String curStatus = String.valueOf(a.getOrDefault("status",""));
   // 幂等保护：审批单已处理（批准/驳回/过期/取消）则直接返回，避免双击或前端重试导致重复执行变更工具
   if (!"PENDING".equals(curStatus)) return Map.of("approvalId",id,"status",curStatus,"alreadyDecided",true);
   Long runId = ((Number)a.get("run_id")).longValue();
   String token=tokens.issue(runId,id);
   db.jdbc().update("update approval_orders set status='APPROVED',approver_id=?,comment=?,execution_token_hash=?,decided_at=current_timestamp where id=?",SecurityUtil.userId(),comment,Hashing.sha256(token),id);
   // 优先唤醒挂起的智能/多智能体子任务；普通模式走原"审批后重执行"路径
   if (!agent.resolveApproval(runId, true, token)) {
     agent.executeAfterApproval(runId, token, id);
   }
   return Map.of("approvalId",id,"status","APPROVED");
 }
 public Map<String,Object> reject(Long id,String comment){
   Map<String,Object> a=db.one("select * from approval_orders where id=?",id);
   if (a == null) throw new RuntimeException("审批单不存在: " + id);
   String curStatus = String.valueOf(a.getOrDefault("status",""));
   if (!"PENDING".equals(curStatus)) return Map.of("approvalId",id,"status",curStatus,"alreadyDecided",true);
   db.jdbc().update("update approval_orders set status='REJECTED',approver_id=?,comment=?,decided_at=current_timestamp where id=?",SecurityUtil.userId(),comment,id);
   Long runId = ((Number)a.get("run_id")).longValue();
   // 优先唤醒挂起的智能/多智能体子任务；普通模式走原"驳回终结"路径
   if (!agent.resolveApproval(runId, false, null)) {
     agent.finalizeRejection(runId,comment);
   }
   return Map.of("approvalId",id,"status","REJECTED");
 }
}
