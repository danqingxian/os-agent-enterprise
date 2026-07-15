package com.osagent.backend.controller;
import com.osagent.backend.agent.LlmGateway;
import com.osagent.backend.common.ApiResponse;
import com.osagent.backend.common.Jsons;
import com.osagent.backend.db.Db;
import com.osagent.backend.dto.Requests.*;
import com.osagent.backend.service.*;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
public class ToolPolicyController {
    private final ToolRegistryService tools;
    private final AdminQueryService q;
    private final SafetyGatewayService safety;
    private final LlmGateway llm;
    private final Db db;

    public ToolPolicyController(ToolRegistryService tools, AdminQueryService q, SafetyGatewayService safety, LlmGateway llm, Db db) {
        this.tools = tools;
        this.q = q;
        this.safety = safety;
        this.llm = llm;
        this.db = db;
    }

    @GetMapping("/tools")
    public ApiResponse<List<Map<String, Object>>> tools(@RequestParam(required = false) Boolean enabled) {
        return ApiResponse.ok(tools.list(enabled));
    }

    @GetMapping("/tools/stats")
    public ApiResponse<Map<String, Object>> toolStats() {
        Map<String, Object> r = new HashMap<>();

        int total = ((Number) db.one("SELECT COUNT(*) as cnt FROM tools").get("cnt")).intValue();
        int enabled = ((Number) db.one("SELECT COUNT(*) as cnt FROM tools WHERE enabled=TRUE").get("cnt")).intValue();
        int highRisk = ((Number) db.one("SELECT COUNT(*) as cnt FROM tools WHERE risk_level='高'").get("cnt")).intValue();
        int needApproval = ((Number) db.one("SELECT COUNT(*) as cnt FROM tools WHERE approval_required=TRUE").get("cnt")).intValue();
        int todayCalls = ((Number) db.one("SELECT COUNT(*) as cnt FROM tool_invocations WHERE DATE(created_at)=CURDATE()").get("cnt")).intValue();
        int yesterdayCalls = ((Number) db.one("SELECT COUNT(*) as cnt FROM tool_invocations WHERE DATE(created_at)=DATE_SUB(CURDATE(), INTERVAL 1 DAY)").get("cnt")).intValue();
        int todayBlocks = ((Number) db.one("SELECT COUNT(*) as cnt FROM safety_decisions WHERE decision='BLOCK' AND DATE(created_at)=CURDATE()").get("cnt")).intValue();
        int yesterdayBlocks = ((Number) db.one("SELECT COUNT(*) as cnt FROM safety_decisions WHERE decision='BLOCK' AND DATE(created_at)=DATE_SUB(CURDATE(), INTERVAL 1 DAY)").get("cnt")).intValue();

        r.put("total", total);
        r.put("enabled", enabled);
        r.put("enabledRate", total > 0 ? Math.round(enabled * 100.0 / total) : 0);
        r.put("highRisk", highRisk);
        r.put("needApproval", needApproval);
        r.put("todayCalls", todayCalls);
        r.put("callTrend", yesterdayCalls > 0 ? "+" + (todayCalls - yesterdayCalls) : "+0");
        r.put("todayBlocks", todayBlocks);
        r.put("blockTrend", yesterdayBlocks > 0 ? "+" + (todayBlocks - yesterdayBlocks) : "+0");

        // 近7天趋势数据
        List<Map<String, Object>> trend = db.list(
            "SELECT DATE(created_at) as d, COUNT(*) as calls FROM tool_invocations WHERE created_at >= DATE_SUB(CURDATE(), INTERVAL 6 DAY) GROUP BY DATE(created_at) ORDER BY d");
        List<Map<String, Object>> blockTrend = db.list(
            "SELECT DATE(created_at) as d, COUNT(*) as blocks FROM safety_decisions WHERE decision='BLOCK' AND created_at >= DATE_SUB(CURDATE(), INTERVAL 6 DAY) GROUP BY DATE(created_at) ORDER BY d");
        r.put("callTrendData", trend);
        r.put("blockTrendData", blockTrend);

        return ApiResponse.ok(r);
    }

    @PostMapping("/tools/dry-run")
    public ApiResponse<Map<String, Object>> dry(@Valid @RequestBody ToolDryRunRequest r) {
        Map<String, Object> tool = tools.get(r.toolName());
        return ApiResponse.ok(safety.validateToolCall(0L, tool, r.args() == null ? Map.of() : r.args()));
    }

    @GetMapping("/tools/invocations")
    public ApiResponse<List<Map<String, Object>>> inv() {
        return ApiResponse.ok(db.list("SELECT * FROM tool_invocations ORDER BY id DESC LIMIT 200"));
    }

    /** 批量导入工具（JSON 数组） */
    @PostMapping("/tools/batch-import")
    public ApiResponse<Map<String, Object>> batchImport(@RequestBody List<Map<String, Object>> toolsList) {
        int success = 0, skip = 0;
        for (Map<String, Object> t : toolsList) {
            String name = (String) t.get("name");
            if (name == null || name.isBlank()) { skip++; continue; }
            // 跳过已存在的
            if (db.opt("select id from tools where name=? and version='1.0.0'", name).isPresent()) { skip++; continue; }
            String title = (String) t.getOrDefault("title", name);
            String category = (String) t.getOrDefault("category", "系统观测");
            String risk = (String) t.getOrDefault("risk_level", t.getOrDefault("risk", "低"));
            String mode = (String) t.getOrDefault("mode", "READ_ONLY");
            String account = (String) t.getOrDefault("executor_account", t.getOrDefault("account", "agent_ro"));
            boolean approval = Boolean.TRUE.equals(t.get("approval_required")) || "需审批".equals(t.get("approval"));
            String schema = t.get("input_schema") != null ? Jsons.toJson(t.get("input_schema")) : "{}";
            String template = (String) t.getOrDefault("template", "");
            String approvalPolicy = (String) t.getOrDefault("approval_policy", t.getOrDefault("approval", "NONE"));
            db.jdbc().update("INSERT INTO tools(name, version, title, description, category, risk_level, mode, input_schema, output_schema, executor_account, approval_required, enabled, approval_policy, call_count, template, timeout) VALUES(?, '1.0.0', ?, ?, ?, ?, ?, ?, '{}', ?, ?, TRUE, ?, 0, ?, '10s')",
                name, title, "", category, risk, mode, schema, account, approval, approvalPolicy, template);
            success++;
        }
        return ApiResponse.ok(Map.of("success", success, "skip", skip, "total", toolsList.size()));
    }

    @GetMapping("/safety/policies")
    public ApiResponse<List<Map<String, Object>>> policies() {
        List<Map<String, Object>> list = db.list(
            "SELECT id, policy_code as code, name, description as description, severity as risk, " +
            "`action`, trigger_count as `trigger`, blocked_count as blocked, hit_rate as hit, " +
            "enabled as status, updated_at FROM safety_policies ORDER BY id");
        java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm");
        for (Map<String, Object> m : list) {
            Object updated = m.get("updated_at");
            if (updated != null) {
                m.put("updated", sdf.format(updated));
            } else {
                m.put("updated", "-");
            }
        }
        return ApiResponse.ok(list);
    }

    @GetMapping("/safety/policies/stats")
    public ApiResponse<Map<String, Object>> policyStats() {
        Map<String, Object> r = new HashMap<>();
        int total = ((Number) db.one("SELECT COUNT(*) as cnt FROM safety_policies").get("cnt")).intValue();
        int enabled = ((Number) db.one("SELECT COUNT(*) as cnt FROM safety_policies WHERE enabled=TRUE").get("cnt")).intValue();
        int highRisk = ((Number) db.one("SELECT COUNT(*) as cnt FROM safety_policies WHERE severity IN ('CRITICAL','HIGH','高')").get("cnt")).intValue();
        int midRisk = ((Number) db.one("SELECT COUNT(*) as cnt FROM safety_policies WHERE severity IN ('MEDIUM','中')").get("cnt")).intValue();
        int lowRisk = ((Number) db.one("SELECT COUNT(*) as cnt FROM safety_policies WHERE severity IN ('LOW','低')").get("cnt")).intValue();
        int todayTrigger = ((Number) db.one("SELECT COALESCE(SUM(trigger_count),0) as cnt FROM safety_policies").get("cnt")).intValue();
        int todayBlocked = ((Number) db.one("SELECT COALESCE(SUM(blocked_count),0) as cnt FROM safety_policies").get("cnt")).intValue();

        r.put("total", total);
        r.put("enabled", enabled);
        r.put("enabledRate", total > 0 ? Math.round(enabled * 100.0 / total) : 0);
        r.put("highRisk", highRisk);
        r.put("midRisk", midRisk);
        r.put("lowRisk", lowRisk);
        r.put("todayTrigger", todayTrigger);
        r.put("todayBlocked", todayBlocked);
        return ApiResponse.ok(r);
    }

    @PostMapping("/safety/policies")
    public ApiResponse<Map<String, Object>> createPolicy(@RequestBody Map<String, Object> body) {
        String name = (String) body.get("name");
        String desc = (String) body.getOrDefault("description", "");
        String type = (String) body.getOrDefault("type", "安全防护");
        String risk = (String) body.getOrDefault("risk", "中");
        long id = db.insert("INSERT INTO safety_policies(policy_code, name, description, severity, action, rule_json, enabled) VALUES(?, ?, ?, ?, 'BLOCK', '{}', TRUE)",
                "POLICY_" + System.currentTimeMillis(), name, desc, risk);
        return ApiResponse.ok(db.one("SELECT id, policy_code as code, name, description as `desc`, severity as risk, action, enabled as status FROM safety_policies WHERE id=?", id));
    }

    @PutMapping("/safety/policies")
    public ApiResponse<Map<String, Object>> updatePolicy(@RequestBody Map<String, Object> body) {
        Long id = ((Number) body.get("id")).longValue();
        String name = (String) body.get("name");
        String desc = (String) body.get("description");
        String risk = (String) body.get("risk");
        db.jdbc().update("UPDATE safety_policies SET name=?, description=?, severity=? WHERE id=?", name, desc, risk, id);
        return ApiResponse.ok(db.one("SELECT id, policy_code as code, name, description as `desc`, severity as risk, action, enabled as status FROM safety_policies WHERE id=?", id));
    }

    @DeleteMapping("/safety/policies/{id}")
    public ApiResponse<Void> deletePolicy(@PathVariable Long id) {
        db.jdbc().update("DELETE FROM safety_policies WHERE id=?", id);
        return ApiResponse.ok(null);
    }

    @PostMapping("/safety/policies/{id}/toggle")
    public ApiResponse<Map<String, Object>> togglePolicy(@PathVariable Long id) {
        Map<String, Object> p = db.one("SELECT enabled FROM safety_policies WHERE id=?", id);
        boolean newEnabled = !Boolean.parseBoolean(String.valueOf(p.get("enabled")));
        db.jdbc().update("UPDATE safety_policies SET enabled=? WHERE id=?", newEnabled, id);
        return ApiResponse.ok(Map.of("id", id, "status", newEnabled ? "启用" : "禁用"));
    }

    @PostMapping("/safety/policies/test")
    public ApiResponse<Map<String, Object>> test(@Valid @RequestBody PolicyTestRequest r) {
        return ApiResponse.ok(safety.inspectInput(0L, r.input()));
    }

    @GetMapping("/safety/decisions")
    public ApiResponse<List<Map<String, Object>>> decisions() {
        return ApiResponse.ok(db.list("SELECT * FROM safety_decisions ORDER BY id DESC LIMIT 200"));
    }

    @PostMapping("/tools/register")
    public ApiResponse<Map<String, Object>> registerTool(@RequestBody Map<String, Object> body) {
        String name = (String) body.get("name");
        String title = (String) body.get("title");
        String category = (String) body.getOrDefault("category", "系统观测");
        String risk = (String) body.getOrDefault("risk", "低");
        String account = (String) body.getOrDefault("account", "ops_ro");
        String approval = (String) body.getOrDefault("approval", "无需审批");
        String template = (String) body.getOrDefault("template", "");
        long id = db.insert("INSERT INTO tools(name, version, title, description, category, risk_level, mode, input_schema, output_schema, executor_account, approval_required, enabled, approval_policy, call_count, template, timeout) VALUES(?, '1.0.0', ?, ?, ?, ?, 'READ_ONLY', '{}', '{}', ?, ?, TRUE, ?, 0, ?, '10s')",
                name, title, "", category, risk, account, "需审批".equals(approval), approval, template);
        return ApiResponse.ok(db.one("SELECT id, name, title, category, risk_level as risk, executor_account as account, approval_policy as approval, approval_required, enabled as status, call_count as calls, template, timeout, `mode`, updated_at FROM tools WHERE id=?", id));
    }

    /** AI 生成命令模板 */
    @PostMapping("/tools/generate-command")
    public ApiResponse<Map<String, Object>> generateCommand(@RequestBody Map<String, Object> body) {
        String name = (String) body.get("name");
        String title = (String) body.get("title");
        String category = (String) body.getOrDefault("category", "");
        String risk = (String) body.getOrDefault("risk", "低");
        String account = (String) body.getOrDefault("account", "root");
        String prompt = """
            你是 Linux 运维命令专家。根据以下工具信息，生成一个 Shell 命令模板。
            要求：
            - 只输出命令本身，不要任何解释
            - 命令中使用 {参数名} 作为占位符（如 {pid}、{path}）
            - 如果是不需要参数的命令（如 df -h），直接输出完整命令
            - 考虑工具的风险等级和分类来选择合适的命令

            工具名称: %s
            工具标题: %s
            分类: %s
            风险等级: %s
            执行账户: %s

            命令模板:""".formatted(name, title, category, risk, account);
        try {
            String cmd = llm.chat("你是 Linux Shell 命令专家，只输出命令模板，不要任何解释或 Markdown。", prompt);
            // 清理输出：去掉可能的 markdown 代码块标记和多余空白
            cmd = cmd.replaceAll("```[a-z]*\\s*", "").replaceAll("`", "").trim();
            return ApiResponse.ok(Map.of("template", cmd));
        } catch (Exception e) {
            return ApiResponse.fail("GENERATE_FAILED", "命令生成失败: " + e.getMessage());
        }
    }

    @PostMapping("/tools/{id}/toggle")
    public ApiResponse<Map<String, Object>> toggleTool(@PathVariable Long id) {
        Map<String, Object> t = db.one("SELECT enabled FROM tools WHERE id=?", id);
        boolean newEnabled = !Boolean.parseBoolean(String.valueOf(t.get("enabled")));
        db.jdbc().update("UPDATE tools SET enabled=? WHERE id=?", newEnabled, id);
        return ApiResponse.ok(Map.of("id", id, "status", newEnabled ? "启用" : "禁用"));
    }
}