package com.osagent.backend.controller;

import com.osagent.backend.common.Jsons;
import com.osagent.backend.db.Db;
import org.springframework.web.bind.annotation.*;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

@RestController
@RequestMapping("/api/v2/approvals")
public class ApprovalDetailController {

    private final Db db;

    public ApprovalDetailController(Db db) {
        this.db = db;
    }

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @GetMapping("/{id}/detail")
    public Map<String, Object> getApprovalDetail(@PathVariable Long id) {
        // 审批单基础信息 + 联表
        Map<String, Object> approval = db.opt("""
            select ao.*, r.session_id, r.raw_input, r.intent_json, r.context_json, r.plan_json,
              n.node_name, n.host as node_host,
              u.username as requester_name, u.display_name as requester_display,
              s.title as session_title
            from approval_orders ao
            left join agent_runs r on ao.run_id = r.id
            left join nodes n on r.node_id = n.id
            left join users u on ao.requester_id = u.id
            left join agent_sessions s on r.session_id = s.id
            where ao.id = ?
            """, id).orElseThrow(() -> new NoSuchElementException("approval not found: " + id));

        Map<String, Object> result = new LinkedHashMap<>();

        // ======= 基本信息 =======
        result.put("id", approval.get("id"));
        result.put("title", approval.getOrDefault("title", "审批单 #" + id));
        result.put("session", approval.get("session_id"));
        result.put("node", approval.getOrDefault("node_host", approval.get("node_name")));
        result.put("status", approvalStatusLabel((String) approval.get("status")));
        result.put("statusRaw", approval.get("status"));

        // 风险等级
        String riskLevel = (String) approval.get("risk_level");
        String riskLabel = riskLabel(riskLevel);
        result.put("risk", riskLabel);
        result.put("riskLevel", riskLevel);

        // 审批类型
        result.put("type", approvalTypeText(approval));

        // 请求人
        result.put("requester", approval.getOrDefault("requester_display",
                approval.getOrDefault("requester_name", "")));

        // 创建时间 / 过期时间
        result.put("created", formatTs(approval.get("created_at")));
        result.put("expiresAt", formatTs(approval.get("expires_at")));
        result.put("decidedAt", formatTs(approval.get("decided_at")));

        // 执行时间 = 过期时间（审批通过后执行的时间窗口）
        result.put("executeAt", formatTs(approval.get("expires_at")));

        // 预计影响 — 从 plan_json 解析
        String impact = "-";
        try {
            String planJson = (String) approval.get("plan_json");
            if (planJson != null && !planJson.isBlank()) {
                Map<String, Object> plan = Jsons.map(planJson);
                Object ri = plan.get("riskLevel");
                Object desc = plan.get("description");
                if (desc != null) impact = String.valueOf(desc);
                else if (ri != null) impact = "风险等级: " + ri;
            }
        } catch (Exception ignored) {}
        result.put("impact", impact);

        // 执行计划 (plan_json 原文，或文本摘要)
        result.put("plan", planSummary(approval));

        // 回滚计划
        result.put("rollbackPlan", approval.getOrDefault("rollback_plan", ""));

        // 审批意见
        result.put("comment", approval.getOrDefault("comment", ""));

        // ======= 证据数据 =======

        // 磁盘证据 — 从 context_json 解析工具输出（context_json 是 JSON 数组，用 list 解析）
        List<Map<String, Object>> diskEvidence = new ArrayList<>();
        try {
            String contextJson = (String) approval.get("context_json");
            if (contextJson != null && !contextJson.isBlank()) {
                List<Map<String, Object>> ctx = Jsons.list(contextJson);
                for (Map<String, Object> item : ctx) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> resultMap = (Map<String, Object>) item.get("result");
                    if (resultMap == null || !resultMap.containsKey("stdout")) continue;
                    String tool = String.valueOf(item.getOrDefault("tool", ""));
                    String stdout = String.valueOf(resultMap.getOrDefault("stdout", ""));
                    // 收集磁盘相关工具的输出（工具名含 disk/df/du 或 stdout 含 Filesystem）
                    boolean isDiskTool = tool.contains("disk") || tool.contains("df") || tool.contains("du")
                            || stdout.contains("Filesystem") || stdout.contains("Size  Used")
                            || (tool.contains("find") && stdout.contains("M\t") || stdout.contains("G\t"));
                    if (isDiskTool) {
                        Map<String, Object> entry = new LinkedHashMap<>();
                        entry.put("mount", String.valueOf(item.getOrDefault("tool", "?")));
                        entry.put("cap", "见命令输出");
                        entry.put("used", "");
                        entry.put("free", "");
                        entry.put("rate", resultMap.getOrDefault("status", "?"));
                        diskEvidence.add(entry);
                    }
                }
            }
        } catch (Exception ignored) {}
        result.put("diskEvidence", diskEvidence);

        // 命令输出 — 从 context_json 汇总每个工具的 stdout/stderr
        List<Map<String, Object>> commandOutputs = new ArrayList<>();
        StringBuilder cmdOut = new StringBuilder();
        try {
            String contextJson = (String) approval.get("context_json");
            if (contextJson != null && !contextJson.isBlank()) {
                List<Map<String, Object>> ctx = Jsons.list(contextJson);
                for (Map<String, Object> item : ctx) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> resultMap = (Map<String, Object>) item.get("result");
                    if (resultMap == null) continue;
                    String tool = String.valueOf(item.getOrDefault("tool", "?"));
                    String stdout = String.valueOf(resultMap.getOrDefault("stdout", ""));
                    String stderr = String.valueOf(resultMap.getOrDefault("stderr", ""));
                    String status = String.valueOf(resultMap.getOrDefault("status", "?"));
                    Object exitCode = resultMap.get("exitCode");
                    Object durationMs = resultMap.get("durationMs");
                    // 文本汇总
                    cmdOut.append("【工具：").append(tool).append("】 状态：").append(status);
                    if (exitCode != null) cmdOut.append(" (exit=").append(exitCode).append(")");
                    cmdOut.append("\n");
                    if (!stdout.isBlank()) cmdOut.append(stdout).append("\n");
                    if (!stderr.isBlank()) cmdOut.append("stderr: ").append(stderr).append("\n");
                    cmdOut.append("\n");
                    // 结构化命令输出条目
                    Map<String, Object> cmdEntry = new LinkedHashMap<>();
                    cmdEntry.put("tool", tool);
                    cmdEntry.put("status", status);
                    cmdEntry.put("exitCode", exitCode);
                    cmdEntry.put("durationMs", durationMs);
                    cmdEntry.put("stdout", stdout.isBlank() ? null : stdout);
                    cmdEntry.put("stderr", stderr.isBlank() ? null : stderr);
                    commandOutputs.add(cmdEntry);
                }
            }
        } catch (Exception ignored) {}
        result.put("commandOutput", cmdOut.toString().isBlank() ? null : cmdOut.toString());
        result.put("commandOutputs", commandOutputs);

        // 意图识别结果
        Map<String, Object> intentResult = new LinkedHashMap<>();
        try {
            String intentJson = (String) approval.get("intent_json");
            if (intentJson != null && !intentJson.isBlank()) {
                Map<String, Object> intent = Jsons.map(intentJson);
                intentResult.put("intentType", intent.getOrDefault("intentType", ""));
                Object targets = intent.get("targetObjects");
                intentResult.put("targets", targets instanceof List<?> ? targets : (targets != null ? List.of(String.valueOf(targets)) : Collections.emptyList()));
                intentResult.put("riskFlag", intent.getOrDefault("riskFlag",
                    intent.getOrDefault("riskLevel", "")));
                intentResult.put("confidence", intent.getOrDefault("confidence", 0));
            }
        } catch (Exception ignored) {}
        result.put("intentResult", intentResult);

        // 知识库参考 — 从 plan_json 提取策略/工具说明作为参考
        List<Map<String, Object>> kbReferences = new ArrayList<>();
        try {
            String planJson = (String) approval.get("plan_json");
            if (planJson != null && !planJson.isBlank()) {
                Map<String, Object> plan = Jsons.map(planJson);
                Object steps = plan.get("steps");
                if (steps instanceof List<?> stepList) {
                    for (Object s : stepList) {
                        if (s instanceof Map<?, ?> sm) {
                            String tool = String.valueOf(sm.get("tool") != null ? sm.get("tool") : "");
                            String reason = String.valueOf(sm.get("reason") != null ? sm.get("reason") : "");
                            if (!tool.isBlank()) {
                                kbReferences.add(Map.of(
                                    "doc", tool,
                                    "similarity", 0.95,
                                    "suggestion", reason.isBlank() ? "执行工具 " + tool : reason
                                ));
                            }
                        }
                    }
                }
            }
            // 如果 plan 中无步骤，从 context_json 的工具列表提取
            if (kbReferences.isEmpty()) {
                String contextJson = (String) approval.get("context_json");
                if (contextJson != null && !contextJson.isBlank()) {
                    List<Map<String, Object>> ctx = Jsons.list(contextJson);
                    for (Map<String, Object> item : ctx) {
                        String tool = String.valueOf(item.getOrDefault("tool", ""));
                        if (!tool.isBlank()) {
                            kbReferences.add(Map.of(
                                "doc", tool,
                                "similarity", 0.9,
                                "suggestion", "工具 " + tool + " 的执行结果"
                            ));
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        result.put("kbReferences", kbReferences);

        return result;
    }

    // ======= 工具方法 =======

    private static String approvalStatusLabel(String status) {
        if (status == null) return "未知";
        return switch (status) {
            case "PENDING" -> "待审批";
            case "APPROVED" -> "已通过";
            case "REJECTED" -> "已驳回";
            default -> status;
        };
    }

    private static String riskLabel(String level) {
        if (level == null) return "-";
        return switch (level.toUpperCase()) {
            case "CRITICAL" -> "严重";
            case "HIGH" -> "警告";
            case "MEDIUM" -> "中危";
            case "LOW" -> "信息";
            default -> level;
        };
    }

    private static String approvalTypeText(Map<String, Object> approval) {
        // 从 plan_json 或 risk_level 推导类型
        try {
            String planJson = (String) approval.get("plan_json");
            if (planJson != null && !planJson.isBlank()) {
                Map<String, Object> plan = Jsons.map(planJson);
                Object mode = plan.get("mode");
                if ("CHANGE".equals(mode)) return "变更操作";
                if ("CHANGE_RISKY".equals(mode)) return "高危命令执行";
                Object steps = plan.get("steps");
                if (steps instanceof List<?> l && !l.isEmpty()) {
                    Object first = l.get(0);
                    if (first instanceof Map<?, ?> fm) {
                        Object t = fm.get("tool");
                        String tool = String.valueOf(t != null ? t : "");
                        if (tool.contains("delete") || tool.contains("rm")) return "文件操作";
                        if (tool.contains("service") || tool.contains("restart")) return "服务管理";
                        if (tool.contains("user") || tool.contains("account")) return "账号权限";
                        if (tool.contains("install") || tool.contains("update")) return "系统变更";
                    }
                }
            }
        } catch (Exception ignored) {}
        String risk = (String) approval.get("risk_level");
        if ("CRITICAL".equals(risk) || "HIGH".equals(risk)) return "高危命令执行";
        return "系统变更";
    }

    private static String planSummary(Map<String, Object> approval) {
        try {
            String planJson = (String) approval.get("plan_json");
            if (planJson != null && !planJson.isBlank()) {
                Map<String, Object> plan = Jsons.map(planJson);
                Object steps = plan.get("steps");
                if (steps instanceof List<?> l) {
                    StringBuilder sb = new StringBuilder();
                    sb.append("执行计划 (共").append(l.size()).append("步):\n");
                    int i = 1;
                    for (Object s : l) {
                        if (s instanceof Map<?, ?> sm) {
                            Object toolObj = sm.get("tool");
                            Object descObj = sm.get("description");
                            sb.append(i++).append(". ").append(toolObj != null ? toolObj : "?")
                                .append(" — ").append(descObj != null ? descObj : "").append("\n");
                        }
                    }
                    return sb.toString().trim();
                }
                return Jsons.toJson(plan);
            }
        } catch (Exception ignored) {}
        return (String) approval.getOrDefault("plan_json", "");
    }

    private static String formatTs(Object ts) {
        if (ts == null) return "-";
        try {
            if (ts instanceof java.sql.Timestamp t) {
                return t.toLocalDateTime().format(FMT);
            }
            if (ts instanceof java.util.Date d) {
                return d.toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime().format(FMT);
            }
            if (ts instanceof String s) return s;
        } catch (Exception ignored) {}
        return String.valueOf(ts);
    }
}