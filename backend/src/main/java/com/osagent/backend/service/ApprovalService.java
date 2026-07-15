package com.osagent.backend.service;
import com.osagent.backend.common.Hashing;
import com.osagent.backend.db.Db;
import com.osagent.backend.security.SecurityUtil;
import org.springframework.stereotype.Service;
import java.util.*;
@Service
public class ApprovalService {
 private final Db db; private final AgentService agent; public ApprovalService(Db db,AgentService agent){this.db=db;this.agent=agent;}

 /** 审批列表 — JOIN agent_runs/nodes/sessions/users 返回完整字段 */
 public List<Map<String,Object>> list(String status){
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
   if (status != null) {
     return db.list(sql + " where ao.status = ? order by ao.id desc limit 200", status);
   }
   return db.list(sql + " order by ao.id desc limit 200");
 }

 public Map<String,Object> approve(Long id,String comment){ Map<String,Object> a=db.one("select * from approval_orders where id=?",id); String token=UUID.randomUUID().toString().replace("-",""); db.jdbc().update("update approval_orders set status='APPROVED',approver_id=?,comment=?,execution_token_hash=?,decided_at=current_timestamp where id=?",SecurityUtil.userId(),comment,Hashing.sha256(token),id); agent.executeAfterApproval(((Number)a.get("run_id")).longValue(), token); return Map.of("approvalId",id,"status","APPROVED"); }
 public Map<String,Object> reject(Long id,String comment){ Map<String,Object> a=db.one("select * from approval_orders where id=?",id); db.jdbc().update("update approval_orders set status='REJECTED',approver_id=?,comment=?,decided_at=current_timestamp where id=?",SecurityUtil.userId(),comment,id); agent.finalizeRejection(((Number)a.get("run_id")).longValue(),comment); return Map.of("approvalId",id,"status","REJECTED"); }
}
