package com.osagent.backend.controller;

import com.osagent.backend.common.Jsons;
import com.osagent.backend.db.Db;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

@RestController
@RequestMapping("/api/v2/runs")
public class RunDetailController {

    private final Db db;

    public RunDetailController(Db db) {
        this.db = db;
    }

    // ==================== 任务详情 ====================

    @GetMapping("/{id}/detail")
    public Map<String, Object> getRunDetail(@PathVariable Long id) {
        // 查 agent_runs 联表 agent_sessions + nodes
        Map<String, Object> run = db.opt(
                "select r.*, s.title as session_title, s.model_name, " +
                "n.node_name, n.host, n.os_version " +
                "from agent_runs r " +
                "left join agent_sessions s on r.session_id = s.id " +
                "left join nodes n on r.node_id = n.id " +
                "where r.id = ?", id)
                .orElseThrow(() -> new NoSuchElementException("run not found: " + id));

        // 统计步骤
        int totalSteps = ((Number) db.one(
                "select count(*) as cnt from task_steps where run_id = ?", id).get("cnt")).intValue();
        int doneInvocations = ((Number) db.one(
                "select count(*) as cnt from tool_invocations where run_id = ? and status = 'SUCCESS'", id).get("cnt")).intValue();

        // 解析 intent_json 获取目标描述
        String goal = null;
        String intentType = null;
        try {
            String intentJson = (String) run.get("intent_json");
            if (intentJson != null && !intentJson.isBlank()) {
                Map<String, Object> intent = Jsons.map(intentJson);
                intentType = String.valueOf(intent.getOrDefault("intentType", ""));
                Object targets = intent.get("targetObjects");
                if (targets != null) {
                    goal = "分析 " + targets + (intentType != null ? " (" + intentType + ")" : "");
                }
            }
        } catch (Exception ignored) {}
        if (goal == null) {
            String rawInput = (String) run.get("raw_input");
            if (rawInput != null) goal = rawInput.length() > 60 ? rawInput.substring(0, 60) + "..." : rawInput;
        }

        // 解析 plan_json 获取风险等级
        String risk = null;
        try {
            String planJson = (String) run.get("plan_json");
            if (planJson != null && !planJson.isBlank()) {
                Map<String, Object> plan = Jsons.map(planJson);
                Object riskLevel = plan.get("riskLevel");
                if (riskLevel != null) risk = String.valueOf(riskLevel);
            }
        } catch (Exception ignored) {}

        // 获取执行账户（从 tool_invocations 关联的 tools 表）
        String account = null;
        try {
            Map<String, Object> acc = db.opt(
                    "select t.executor_account from tool_invocations ti " +
                    "join tools t on ti.tool_id = t.id " +
                    "where ti.run_id = ? limit 1", id).orElse(null);
            if (acc != null) account = (String) acc.get("executor_account");
        } catch (Exception ignored) {}

        // 获取关联审批
        String approvalStatus = null;
        try {
            Map<String, Object> approval = db.opt(
                    "select status from approval_orders where run_id = ? order by id desc limit 1", id).orElse(null);
            if (approval != null) approvalStatus = (String) approval.get("status");
        } catch (Exception ignored) {}

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("session", run.get("session_id"));
        result.put("title", run.getOrDefault("session_title", "任务 #" + id));
        result.put("status", run.get("status"));
        result.put("goal", goal != null ? goal : "");
        result.put("node", run.getOrDefault("host", run.getOrDefault("node_name", "")));
        result.put("nodeId", run.get("node_id"));
        result.put("nodeName", run.get("node_name"));
        result.put("osVersion", run.get("os_version"));
        result.put("modelName", run.get("model_name"));
        result.put("priority", intentType != null ? intentType : "");
        result.put("risk", risk != null ? risk : "");
        result.put("account", account != null ? account : "");
        result.put("approvalStatus", approvalStatus != null ? approvalStatus : "");
        result.put("steps", totalSteps);
        result.put("done", doneInvocations);
        result.put("finalAnswer", run.get("final_answer"));
        result.put("rawInput", run.get("raw_input"));
        result.put("time", formatTs(run.get("started_at")));
        result.put("updatedAt", formatTs(run.get("updated_at")));
        result.put("traceId", run.get("trace_id"));
        return result;
    }

    // ==================== 执行步骤 ====================

    @GetMapping("/{id}/steps")
    public List<Map<String, Object>> getRunSteps(@PathVariable Long id) {
        List<Map<String, Object>> steps = new ArrayList<>();

        // 1. 管线阶段步骤（从 task_steps）
        List<Map<String, Object>> stageSteps = db.list(
                "select step_key, agent_name, status, summary, created_at " +
                "from task_steps where run_id = ? order by id", id);

        for (Map<String, Object> step : stageSteps) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("title", labelForStep((String) step.get("step_key")));
            item.put("command", String.valueOf(step.getOrDefault("step_key", "")));
            item.put("time", formatTs(step.get("created_at")));
            item.put("done", "SUCCESS".equals(step.get("status")));
            item.put("type", "stage");
            item.put("status", step.get("status"));
            item.put("summary", step.get("summary"));
            steps.add(item);
        }

        // 2. 工具执行步骤（从 tool_invocations）
        List<Map<String, Object>> toolSteps = db.list(
                "select ti.*, t.name as tool_name, t.title as tool_title, t.category " +
                "from tool_invocations ti " +
                "left join tools t on ti.tool_id = t.id " +
                "where ti.run_id = ? order by ti.id", id);

        for (Map<String, Object> inv : toolSteps) {
            Map<String, Object> item = new LinkedHashMap<>();
            String toolName = String.valueOf(inv.getOrDefault("tool_name",
                    inv.getOrDefault("tool_id", "?")));
            String toolTitle = (String) inv.get("tool_title");
            item.put("title", toolTitle != null ? toolTitle : toolName);
            item.put("command", toolName);
            item.put("time", formatTs(inv.get("created_at")));
            item.put("done", "SUCCESS".equals(inv.get("status")));
            item.put("type", "tool");
            item.put("tool", toolName);
            item.put("status", inv.get("status"));
            item.put("duration", formatDuration(inv.get("duration_ms")));
            item.put("exitCode", inv.get("exit_code"));
            steps.add(item);
        }

        return steps;
    }

    // ==================== 工具调用记录 ====================

    @GetMapping("/{id}/invocations")
    public List<Map<String, Object>> getRunInvocations(@PathVariable Long id) {
        List<Map<String, Object>> rows = db.list(
                "select ti.*, t.name as tool_name, t.title as tool_title, " +
                "t.risk_level, t.category " +
                "from tool_invocations ti " +
                "left join tools t on ti.tool_id = t.id " +
                "where ti.run_id = ? order by ti.id", id);

        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> inv = new LinkedHashMap<>();
            inv.put("tool", row.getOrDefault("tool_name", row.get("tool_id")));
            inv.put("title", row.get("tool_title"));
            inv.put("command", row.get("tool_name"));
            inv.put("risk", row.get("risk_level"));
            inv.put("category", row.get("category"));
            inv.put("result", row.get("status"));
            inv.put("duration", formatDuration(row.get("duration_ms")));
            inv.put("durationMs", row.get("duration_ms"));
            inv.put("exitCode", row.get("exit_code"));
            inv.put("args", row.get("args_json"));
            inv.put("time", formatTs(row.get("created_at")));
            result.add(inv);
        }
        return result;
    }

    // ==================== 日志输出 ====================

    @GetMapping("/{id}/logs")
    public Map<String, Object> getRunLogs(@PathVariable Long id) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("session", id);

        List<String> logs = new ArrayList<>();

        // 1. 状态变更日志（从 task_steps）
        List<Map<String, Object>> stepLogs = db.list(
                "select step_key, agent_name, status, summary, created_at " +
                "from task_steps where run_id = ? order by id", id);

        for (Map<String, Object> step : stepLogs) {
            String time = formatTs(step.get("created_at"));
            String stage = (String) step.get("step_key");
            String label = labelForStep(stage);
            logs.add(String.format("[%s] INFO  AgentService - 阶段: %s (%s)", time, label, step.get("status")));
        }

        // 2. 审计日志
        try {
            Map<String, Object> run = db.opt("select trace_id from agent_runs where id = ?", id).orElse(null);
            if (run != null && run.get("trace_id") != null) {
                String traceId = (String) run.get("trace_id");
                List<Map<String, Object>> audits = db.list(
                        "select action, detail_json, created_at from audit_logs " +
                        "where trace_id = ? order by id", traceId);
                for (Map<String, Object> audit : audits) {
                    String time = formatTs(audit.get("created_at"));
                    String action = (String) audit.get("action");
                    logs.add(String.format("[%s] INFO  AuditService - %s, trace=%s", time, action, traceId));
                }
            }
        } catch (Exception ignored) {}

        // 3. 工具执行日志
        List<Map<String, Object>> tools = db.list(
                "select ti.*, t.name as tool_name " +
                "from tool_invocations ti left join tools t on ti.tool_id = t.id " +
                "where ti.run_id = ? order by ti.id", id);

        for (Map<String, Object> tool : tools) {
            String time = formatTs(tool.get("created_at"));
            String tName = (String) tool.getOrDefault("tool_name", "?");
            String status = (String) tool.get("status");
            Object dur = tool.get("duration_ms");
            logs.add(String.format("[%s] INFO  ExecutorClient - 执行 %s → %s (%sms)",
                    time, tName, status, dur));
        }

        // 4. 最终结果
        try {
            Map<String, Object> r = db.one("select status, final_answer from agent_runs where id = ?", id);
            String finalStatus = (String) r.get("status");
            logs.add(String.format("[%s] INFO  AgentService - 任务完成: %s",
                    formatTsNow(), finalStatus));
        } catch (Exception ignored) {}

        result.put("logs", logs);
        return result;
    }

    // ==================== 工具方法 ====================

    private static String labelForStep(String key) {
        if (key == null) return "未知";
        return switch (key) {
            case "CREATED" -> "创建任务";
            case "INPUT_CHECKING" -> "输入检查";
            case "COLLECTING_CONTEXT" -> "收集上下文";
            case "PLANNING" -> "规划中";
            case "SAFETY_CHECKING" -> "安全校验";
            case "WAITING_APPROVAL" -> "等待审批";
            case "APPROVED" -> "已审批";
            case "EXECUTING" -> "执行中";
            case "VERIFYING" -> "验证结果";
            case "SUCCESS" -> "成功完成";
            case "BLOCKED" -> "已阻断";
            case "FAILED" -> "执行失败";
            case "CANCELLED" -> "已取消";
            case "TIMEOUT" -> "超时";
            case "ROLLBACK_REQUIRED" -> "需回滚";
            default -> key;
        };
    }

    private static String formatTs(Object ts) {
        if (ts == null) return "-";
        try {
            if (ts instanceof java.sql.Timestamp t) {
                return t.toLocalDateTime().format(DateTimeFormatter.ofPattern("MM-dd HH:mm:ss"));
            }
            if (ts instanceof java.util.Date d) {
                return d.toInstant().atZone(ZoneId.systemDefault())
                        .toLocalDateTime().format(DateTimeFormatter.ofPattern("MM-dd HH:mm:ss"));
            }
        } catch (Exception ignored) {}
        return String.valueOf(ts);
    }

    private static String formatTsNow() {
        return Instant.now().atZone(ZoneId.systemDefault())
                .toLocalDateTime().format(DateTimeFormatter.ofPattern("MM-dd HH:mm:ss"));
    }

    private static String formatDuration(Object ms) {
        if (ms == null) return "-";
        try {
            long value = ((Number) ms).longValue();
            if (value < 1000) return value + "ms";
            return String.format("%.2fs", value / 1000.0);
        } catch (Exception e) {
            return String.valueOf(ms);
        }
    }
}