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
            String outputSchema = t.get("output_schema") != null ? Jsons.toJson(t.get("output_schema")) : "{}";
            String template = (String) t.getOrDefault("template", "");
            validateTemplate(template);
            String approvalPolicy = (String) t.getOrDefault("approval_policy", t.getOrDefault("approval", "NONE"));
            db.jdbc().update("INSERT INTO tools(name, version, title, description, category, risk_level, mode, input_schema, output_schema, executor_account, approval_required, enabled, approval_policy, call_count, template, timeout) VALUES(?, '1.0.0', ?, ?, ?, ?, ?, ?, ?, ?, ?, TRUE, ?, 0, ?, '10s')",
                name, title, "", category, risk, mode, schema, outputSchema, account, approval, approvalPolicy, template);
            success++;
        }
        return ApiResponse.ok(Map.of("success", success, "skip", skip, "total", toolsList.size()));
    }

    @GetMapping("/safety/policies")
    public ApiResponse<List<Map<String, Object>>> policies() {
        List<Map<String, Object>> raw = db.list("SELECT * FROM safety_policies ORDER BY id");
        java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm");
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> m : raw) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", m.get("id"));
            r.put("code", m.get("policy_code"));
            r.put("name", m.get("name"));
            r.put("description", m.getOrDefault("description", ""));
            r.put("risk", m.get("severity"));
            r.put("action", m.get("action"));
            r.put("trigger", m.getOrDefault("trigger_count", 0));
            r.put("blocked", m.getOrDefault("blocked_count", 0));
            r.put("hit", m.getOrDefault("hit_rate", 0));
            r.put("status", m.get("enabled"));
            // updated_at: 列可能不存在，不存在时使用 created_at 兜底
            Object updated = m.get("updated_at");
            if (updated == null) updated = m.get("created_at");
            String updatedStr = "-";
            if (updated instanceof java.util.Date d) {
                updatedStr = sdf.format(d);
            } else if (updated != null) {
                // 兼容列类型为 VARCHAR 或值被存成字符串的情况，避免 DateFormat.format 抛
                // "Cannot format given Object as a Date"
                updatedStr = String.valueOf(updated);
            }
            r.put("updated", updatedStr);
            list.add(r);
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
        // trigger_count / blocked_count 列可能不存在（V17 动态 SQL 失败时），做容错
        int todayTrigger = 0;
        int todayBlocked = 0;
        try {
            todayTrigger = ((Number) db.one("SELECT COALESCE(SUM(trigger_count),0) as cnt FROM safety_policies").get("cnt")).intValue();
        } catch (Exception ignored) { /* 列不存在，返回 0 */ }
        try {
            todayBlocked = ((Number) db.one("SELECT COALESCE(SUM(blocked_count),0) as cnt FROM safety_policies").get("cnt")).intValue();
        } catch (Exception ignored) { /* 列不存在，返回 0 */ }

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
        validateTemplate(template);
        String inputSchema = body.get("input_schema") != null ? Jsons.toJson(body.get("input_schema")) : "{}";
        String outputSchema = body.get("output_schema") != null ? Jsons.toJson(body.get("output_schema")) : "{}";
        long id = db.insert("INSERT INTO tools(name, version, title, description, category, risk_level, mode, input_schema, output_schema, executor_account, approval_required, enabled, approval_policy, call_count, template, timeout) VALUES(?, '1.0.0', ?, ?, ?, ?, 'READ_ONLY', ?, ?, ?, ?, TRUE, ?, 0, ?, '10s')",
                name, title, "", category, risk, inputSchema, outputSchema, account, "需审批".equals(approval), approval, template);
        return ApiResponse.ok(tools.describe(db.one("SELECT id, name, title, category, risk_level as risk, executor_account as account, approval_policy as approval, approval_required, enabled as status, call_count as calls, template, timeout, `mode`, updated_at FROM tools WHERE id=?", id)));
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

    /** 更新工具配置（命令模板、schema、账户、审批、超时等），支持部分字段更新 */
    @PutMapping("/tools/{id}")
    public ApiResponse<Map<String, Object>> updateTool(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Map<String, Object> t = db.one("SELECT * FROM tools WHERE id=?", id);
        if (t == null) return ApiResponse.fail("NOT_FOUND", "工具不存在或已被删除");
        String title = (String) body.getOrDefault("title", t.get("title"));
        String category = (String) body.getOrDefault("category", t.get("category"));
        String risk = (String) body.getOrDefault("risk", t.get("risk_level"));
        String mode = (String) body.getOrDefault("mode", t.get("mode"));
        String account = (String) body.getOrDefault("account", t.get("executor_account"));
        String approval = (String) body.getOrDefault("approval", t.get("approval_policy") != null ? t.get("approval_policy") : "无需审批");
        boolean approvalRequired = "需审批".equals(approval) || Boolean.TRUE.equals(body.get("approval_required"));
        String template = (String) body.getOrDefault("template", t.get("template") != null ? t.get("template") : "");
        validateTemplate(template);
        String timeout = (String) body.getOrDefault("timeout", t.get("timeout") != null ? t.get("timeout") : "10s");
        String inputSchema = schemaString(t, "input_schema");
        if (body.containsKey("input_schema")) inputSchema = schemaString(body, "input_schema");
        String outputSchema = schemaString(t, "output_schema");
        if (body.containsKey("output_schema")) outputSchema = schemaString(body, "output_schema");
        db.jdbc().update("UPDATE tools SET title=?, category=?, risk_level=?, mode=?, executor_account=?, approval_required=?, approval_policy=?, template=?, input_schema=?, output_schema=?, timeout=? WHERE id=?",
            title, category, risk, mode, account, approvalRequired, approval, template, inputSchema, outputSchema, timeout, id);
        return ApiResponse.ok(tools.describe(db.one("SELECT id, name, title, category, risk_level as risk, executor_account as account, approval_policy as approval, approval_required, enabled as status, call_count as calls, template, timeout, `mode`, input_schema, output_schema, updated_at FROM tools WHERE id=?", id)));
    }

    /** 工具 schema 字段序列化：String 原样（文本域输入），对象转 JSON，空值回退 "{}" */
    private static String schemaString(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v == null || (v instanceof String s && s.isBlank())) return "{}";
        if (v instanceof String s) return s;
        return Jsons.toJson(v);
    }

    @PostMapping("/tools/{id}/toggle")
    public ApiResponse<Map<String, Object>> toggleTool(@PathVariable Long id) {
        Map<String, Object> t = db.one("SELECT enabled FROM tools WHERE id=?", id);
        boolean newEnabled = !Boolean.parseBoolean(String.valueOf(t.get("enabled")));
        db.jdbc().update("UPDATE tools SET enabled=? WHERE id=?", newEnabled, id);
        return ApiResponse.ok(Map.of("id", id, "status", newEnabled ? "启用" : "禁用"));
    }

    /** 删除工具：物理删除；若已有工具调用记录则拒绝（保护审计历史，建议改用禁用） */
    @DeleteMapping("/tools/{id}")
    public ApiResponse<Map<String, Object>> deleteTool(@PathVariable Long id) {
        Map<String, Object> t = db.opt("SELECT id, name FROM tools WHERE id=?", id).orElse(null);
        if (t == null) return ApiResponse.fail("NOT_FOUND", "工具不存在或已被删除");
        long used = ((Number) db.one("SELECT COUNT(*) AS cnt FROM tool_invocations WHERE tool_id=?", id).get("cnt")).longValue();
        if (used > 0) {
            return ApiResponse.fail("IN_USE", "工具「" + t.get("name") + "」已有 " + used + " 条调用记录，为保护审计历史不允许物理删除；如需停用请使用「禁用」");
        }
        db.jdbc().update("DELETE FROM tools WHERE id=?", id);
        return ApiResponse.ok(Map.of("deleted", id, "name", t.get("name")));
    }

    /**
     * 注册/修改工具模板时的安全校验（与 Executor 侧 SafeCommandExecutor.assertTemplateExecutableAllowed 同源，改一侧须同步另一侧）。
     *
     * 模板是"注册一个新工具"的唯一自由输入，如果不校验，注册工具就成了绕过工具白名单的合法通道：
     *  · shell 控制符：会把参数拼接变成命令注入面；
     *  · 解释器（bash/python/awk…）：`bash -c {cmd}` 会把参数变成可执行代码；
     *  · 提权器（sudo/su/pkexec…）：把模板变成任意提权入口；
     *  · 非系统目录的可执行文件：等于允许运行用户自带的脚本。
     * 组合工具（JSON 定义）不走命令执行，因此放行。
     */
    private static final java.util.List<String> TEMPLATE_DENY_BINARIES = java.util.List.of(
        "sh","bash","dash","zsh","ksh","csh","tcsh","fish","env","xargs","nohup","setsid","timeout","nice","ionice","stdbuf","script",
        "sudo","su","runuser","doas","pkexec","chroot","unshare","nsenter","systemd-run",
        "python","python2","python3","perl","ruby","php","node","lua","tclsh","expect","awk","gawk","mawk","sed","ed","vi","vim","emacs","find","tee");
    private static final java.util.List<String> TEMPLATE_BIN_DIRS = java.util.List.of(
        "/usr/local/sbin","/usr/local/bin","/usr/sbin","/usr/bin","/sbin","/bin");
    /**
     * 会改变系统状态的命令一律不能注册成模板工具。
     *
     * 模板工具走的是"命令模板"通道，不经过工具注册表里的变更语义（风险等级/审批策略），
     * 所以一条 `rm -f {path}` 模板等于给自己开了一个免审批的删除接口。模板只能是只读命令，
     * 需要变更就去用注册表里已定义、带审批策略的那些工具。
     * 与 Executor 的 SafeCommandExecutor.TEMPLATE_MUTATING_BINARIES 保持一致，改一侧须同步另一侧。
     */
    private static final java.util.Set<String> TEMPLATE_MUTATING_BINARIES = java.util.Set.of(
        "rm","unlink","rmdir","mv","cp","install","truncate","dd","touch","mkdir",
        "chmod","chown","chgrp","setfacl","setcap","kill","pkill","killall",
        "reboot","shutdown","poweroff","halt","mount","umount","fdisk","parted",
        "dnf","yum","apt","apt-get","dpkg","rpm","tee","tar","gzip","gunzip");
    /** systemctl 的只读子命令；restart/stop/start 等一律拒绝 */
    private static final java.util.Set<String> SYSTEMCTL_READ_VERBS = java.util.Set.of(
        "status","show","is-active","is-enabled","is-failed","list-units","list-unit-files");

    public static void validateTemplate(String template) {
        if (template == null) return;
        String tpl = template.trim();
        if (tpl.isEmpty()) return;
        if (tpl.startsWith("{")) return; // 组合工具 JSON 定义，不进命令执行路径
        if (tpl.indexOf('\n') >= 0 || tpl.indexOf('\r') >= 0 || tpl.matches(".*[;|&<>`$()].*"))
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST, "命令模板禁止 shell 控制符（; | & < > ` $ ( ) 与换行）");
        String first = tpl.split("\\s+")[0].replaceAll("^[\"']|[\"']$", "");
        String base = first.contains("/") ? first.substring(first.lastIndexOf('/') + 1) : first;
        String baseNoVer = base.replaceAll("[0-9.]+$", "");
        if (TEMPLATE_DENY_BINARIES.contains(base) || TEMPLATE_DENY_BINARIES.contains(baseNoVer))
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST,
                "命令模板禁止使用解释器/提权器作为首项：" + base + "（请注册具体运维命令，如 systemctl / nginx / cat）");
        if (TEMPLATE_MUTATING_BINARIES.contains(base) || TEMPLATE_MUTATING_BINARIES.contains(baseNoVer))
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST,
                "命令模板只能是只读命令，禁止注册会改变系统状态的命令：" + base
                    + "（变更动作请使用工具注册表中带审批策略的工具，如 os.file.delete / os.service.restart）");
        if ("systemctl".equals(base) || "service".equals(base)) {
            String[] parts = tpl.split("\\s+");
            String verb = parts.length > 1 ? parts[1].toLowerCase(java.util.Locale.ROOT) : "";
            if (!SYSTEMCTL_READ_VERBS.contains(verb))
                throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST,
                    "命令模板中的 systemctl 只允许只读子命令 " + SYSTEMCTL_READ_VERBS + "，实际：" + verb
                        + "（重启/停止服务请使用 os.service.restart，它带审批策略）");
        }
        if (first.startsWith("/")) {
            String parent = first.substring(0, first.lastIndexOf('/'));
            if (!TEMPLATE_BIN_DIRS.contains(parent))
                throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST,
                    "命令模板可执行文件必须位于系统目录 " + TEMPLATE_BIN_DIRS + "，实际：" + first);
        } else if (!first.matches("[A-Za-z0-9._-]+")) {
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST, "命令模板可执行文件名非法：" + first);
        }
    }
}
