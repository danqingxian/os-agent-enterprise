package com.osagent.backend.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.osagent.backend.db.Db;
import com.osagent.backend.security.JwtService;
import com.osagent.backend.service.AuditService;
import com.osagent.backend.service.ExecutorClient;
import com.osagent.backend.service.SafetyGatewayService;
import com.osagent.backend.service.ToolRegistryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * MCP（Model Context Protocol）服务端门面。
 *
 * 把已有的运维工具注册表按 MCP 协议对外暴露，使任意 MCP 客户端（Claude Desktop / IDE / 其它 Agent 框架）
 * 都能发现并调用本系统的运维工具，而不必了解内部 REST 细节。
 *
 * 传输：Streamable HTTP，单端点 POST /api/v1/mcp，JSON-RPC 2.0。
 * 方法：initialize、notifications/initialized、ping、tools/list、tools/call。
 *
 * 安全边界（关键）：MCP 调用**不携带审批票据**，而 Executor 的写操作必须凭一次性审批票据才放行，
 * 因此经 MCP 进来的调用在内核层面就无法执行变更动作——协议开放不等于安全护栏被绕开。
 * 变更类工具在这里直接以 MCP 错误返回，并提示改走 /chat 的审批闭环。
 * 每次调用都写 audit_logs，保持与需求 5 的推理链路溯源一致。
 */
@RestController
@RequestMapping("/mcp")
public class McpController {

    private static final Logger log = LoggerFactory.getLogger(McpController.class);
    /** 未协商时使用的协议版本；客户端声明了合法版本则回显其版本，保证跨版本可用 */
    private static final String DEFAULT_PROTOCOL_VERSION = "2025-06-18";
    private static final String SERVER_NAME = "os-agent-enterprise";
    private static final String SERVER_VERSION = "1.0.0";

    private final Db db;
    private final ToolRegistryService registry;
    private final SafetyGatewayService safety;
    private final ExecutorClient executor;
    private final AuditService audit;
    private final JwtService jwt;
    private final ObjectMapper mapper = new ObjectMapper();

    @Value("${app.mcp.access-token:}")
    private String mcpToken;

    public McpController(Db db, ToolRegistryService registry, SafetyGatewayService safety,
                         ExecutorClient executor, AuditService audit, JwtService jwt) {
        this.db = db;
        this.registry = registry;
        this.safety = safety;
        this.executor = executor;
        this.audit = audit;
        this.jwt = jwt;
    }

    /**
     * MCP 单端点：接受单个 JSON-RPC 请求或批量数组。
     * 通知类消息（notifications/*）按 JSON-RPC 规范没有响应体，这里返回 202 Accepted。
     */
    @PostMapping(consumes = MediaType.ALL_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> rpc(@RequestHeader(value = "Authorization", required = false) String authorization,
                                      @RequestBody(required = false) Object body) {
        if (!authorized(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(error(null, -32001, "unauthorized: 需要 Bearer <JWT> 或已配置的 MCP_ACCESS_TOKEN"));
        }
        if (body instanceof List<?> batch) {
            List<Object> out = new ArrayList<>();
            for (Object one : batch) {
                Object r = dispatch(one);
                if (r != null) out.add(r);
            }
            return out.isEmpty() ? ResponseEntity.accepted().build() : ResponseEntity.ok(out);
        }
        Object result = dispatch(body);
        return result == null ? ResponseEntity.accepted().build() : ResponseEntity.ok(result);
    }

    /** 便于运维自检：GET 返回服务端能力概览（非 MCP 协议的一部分）。 */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> info(@RequestHeader(value = "Authorization", required = false) String authorization) {
        if (!authorized(authorization)) return Map.of("error", "unauthorized");
        return Map.of(
            "protocol", "MCP / JSON-RPC 2.0 over Streamable HTTP",
            "protocolVersion", DEFAULT_PROTOCOL_VERSION,
            "endpoint", "POST /api/v1/mcp",
            "methods", List.of("initialize", "notifications/initialized", "ping", "tools/list", "tools/call"),
            "serverInfo", Map.of("name", SERVER_NAME, "version", SERVER_VERSION),
            "toolCount", listTools().size(),
            "writePolicy", "MCP 调用不携带审批票据，变更类工具在此拒绝，须走 /chat 审批闭环");
    }

    private boolean authorized(String authorization) {
        String token = authorization != null && authorization.startsWith("Bearer ")
            ? authorization.substring(7).trim() : "";
        if (token.isEmpty()) return false;
        if (mcpToken != null && !mcpToken.isBlank() && mcpToken.equals(token)) return true;
        try {
            return jwt.verify(token) != null;
        } catch (Exception e) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private Object dispatch(Object body) {
        Map<String, Object> req;
        try {
            req = mapper.convertValue(body, Map.class);
        } catch (Exception e) {
            return error(null, -32700, "parse error");
        }
        if (req == null) return error(null, -32600, "invalid request");
        Object id = req.get("id");
        String method = String.valueOf(req.getOrDefault("method", ""));
        Map<String, Object> params = req.get("params") instanceof Map<?, ?> m
            ? (Map<String, Object>) mapper.convertValue(m, Map.class) : Map.of();

        try {
            switch (method) {
                case "initialize": {
                    String version = DEFAULT_PROTOCOL_VERSION;
                    return result(id, Map.of(
                        "protocolVersion", version,
                        "capabilities", Map.of("tools", Map.of("listChanged", false)),
                        "serverInfo", Map.of("name", SERVER_NAME, "version", SERVER_VERSION),
                        "instructions", "智能运维 Agent 的 OS 工具集。只读工具可直接调用；"
                            + "变更类动作需经本系统 /chat 的安全校验与人工审批闭环，MCP 通道不放行。"));
                }
                // 通知类消息没有 id，按 JSON-RPC 规范不返回响应体
                case "notifications/initialized":
                case "notifications/cancelled":
                    return null;
                case "ping":
                    return result(id, Map.of());
                case "tools/list":
                    return result(id, Map.of("tools", listTools()));
                case "tools/call":
                    return callTool(id, params);
                default:
                    return error(id, -32601, "method not found: " + method);
            }
        } catch (Exception e) {
            log.warn("MCP 方法 {} 处理失败: {}", method, e.getMessage());
            return error(id, -32603, "internal error: " + e.getMessage());
        }
    }

    /** 工具清单：直接来自工具注册表，与 /chat 用的是同一份元数据，不存在两套工具定义。 */
    private List<Map<String, Object>> listTools() {
        List<Map<String, Object>> rows = db.list(
            "select name, title, description, category, risk_level, mode, input_schema, approval_required "
            + "from tools where enabled=TRUE order by name");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> t : rows) {
            String name = String.valueOf(t.get("name"));
            boolean change = isChangeTool(t);
            String desc = String.valueOf(t.getOrDefault("description", t.getOrDefault("title", name)));
            out.add(Map.of(
                "name", name,
                "title", String.valueOf(t.getOrDefault("title", name)),
                "description", desc + (change
                    ? "（变更类动作：MCP 通道只做预演/拒绝，实际执行须经审批闭环）"
                    : "（只读）"),
                "inputSchema", toJsonSchema(t.get("input_schema")),
                "annotations", Map.of(
                    "readOnlyHint", !change,
                    "destructiveHint", change,
                    "category", String.valueOf(t.getOrDefault("category", "")),
                    "riskLevel", String.valueOf(t.getOrDefault("risk_level", "")))));
        }
        return out;
    }

    private boolean isChangeTool(Map<String, Object> t) {
        String mode = String.valueOf(t.getOrDefault("mode", ""));
        Object approval = t.get("approval_required");
        boolean needsApproval = Boolean.TRUE.equals(approval)
            || (approval instanceof Number n && n.intValue() == 1);
        return mode.startsWith("CHANGE") || needsApproval;
    }

    /**
     * 把注册表里的宽松参数描述转成合法 JSON Schema。
     * 已经是标准 schema 的原样透传；形如 {"path":"allowlisted"} 的键值描述转成 string 属性 + description。
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> toJsonSchema(Object raw) {
        Map<String, Object> empty = Map.of("type", "object", "properties", Map.of());
        if (raw == null) return empty;
        String text = String.valueOf(raw).trim();
        if (text.isEmpty() || "{}".equals(text)) return empty;
        try {
            Map<String, Object> parsed = mapper.readValue(text, Map.class);
            if ("object".equals(parsed.get("type")) && parsed.get("properties") instanceof Map) return parsed;
            Map<String, Object> props = new LinkedHashMap<>();
            List<String> required = new ArrayList<>();
            for (Map.Entry<String, Object> e : parsed.entrySet()) {
                String hint = String.valueOf(e.getValue());
                String type = hint.contains("integer") ? "integer"
                    : hint.contains("boolean") ? "boolean"
                    : hint.contains("array") || hint.startsWith("[") ? "array" : "string";
                props.put(e.getKey(), Map.of("type", type, "description", hint));
                if (hint.contains("required")) required.add(e.getKey());
            }
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", props);
            if (!required.isEmpty()) schema.put("required", required);
            return schema;
        } catch (Exception e) {
            return empty;
        }
    }

    /** 工具调用：同样先过安全网关，再交给 Executor；不签发审批票据，故内核层面无法写。 */
    @SuppressWarnings("unchecked")
    private Object callTool(Object id, Map<String, Object> params) {
        String name = String.valueOf(params.getOrDefault("name", "")).trim();
        Map<String, Object> args = params.get("arguments") instanceof Map<?, ?> m
            ? (Map<String, Object>) mapper.convertValue(m, Map.class) : new LinkedHashMap<>();
        if (name.isEmpty()) return error(id, -32602, "invalid params: name required");

        Optional<Map<String, Object>> found = db.opt(
            "select * from tools where name=? and enabled=TRUE order by id limit 1", name);
        if (found.isEmpty()) return error(id, -32602, "unknown tool: " + name);
        Map<String, Object> tool = found.get();

        if (isChangeTool(tool)) {
            audit.log(null, "MCP_TOOL_CALL_REFUSED", "tool", name,
                Map.of("tool", name, "args", args, "reason", "change tool via MCP"), "中");
            return toolError(id, "工具 " + name + " 属于变更类动作。MCP 通道不签发审批票据，"
                + "执行器在内核层面也不会放行写操作。请在本系统 /chat 内发起，经安全校验与人工审批后执行。");
        }

        // 与 /chat 相同的安全网关：MCP 不是绕过护栏的旁路
        Map<String, Object> verdict = safety.validateToolCall(0L, tool, args);
        if ("BLOCK".equals(String.valueOf(verdict.get("decision")))) {
            audit.log(null, "MCP_TOOL_CALL_BLOCKED", "tool", name,
                Map.of("tool", name, "args", args, "verdict", verdict), "高");
            return toolError(id, "安全网关拒绝：" + verdict.getOrDefault("reason", "命中阻断策略"));
        }

        long nodeId = db.opt("select id from nodes order by id limit 1")
            .map(n -> ((Number) n.get("id")).longValue()).orElse(1L);
        Map<String, Object> out;
        try {
            out = executor.execute(0L, nodeId, name, args, null, false,
                String.valueOf(tool.getOrDefault("template", "")));
        } catch (Exception e) {
            return toolError(id, "执行器不可用：" + e.getMessage());
        }
        if (out == null) return toolError(id, "执行器无响应");

        String status = String.valueOf(out.getOrDefault("status", "FAILED"));
        String stdout = String.valueOf(out.getOrDefault("stdout", ""));
        String stderr = String.valueOf(out.getOrDefault("stderr", ""));
        audit.log(null, "MCP_TOOL_CALL", "tool", name,
            Map.of("tool", name, "args", args, "status", status, "exitCode", out.getOrDefault("exitCode", 0)), "低");

        boolean failed = !"SUCCESS".equals(status) && !"DRY_RUN".equals(status);
        String text = failed
            ? (stderr.isBlank() ? "工具执行失败，status=" + status : stderr)
            : (stdout.isBlank() ? "(no output)" : stdout);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("content", List.of(Map.of("type", "text", "text", safety.redact(text))));
        res.put("isError", failed);
        res.put("structuredContent", Map.of(
            "status", status,
            "exitCode", out.getOrDefault("exitCode", 0),
            "durationMs", out.getOrDefault("durationMs", 0),
            "normalized", out.getOrDefault("normalized", Map.of())));
        return result(id, res);
    }

    /** 工具层错误按 MCP 约定放在 result.isError，而不是 JSON-RPC 协议错误。 */
    private Object toolError(Object id, String message) {
        return result(id, Map.of(
            "content", List.of(Map.of("type", "text", "text", message)),
            "isError", true));
    }

    private Map<String, Object> result(Object id, Object payload) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("jsonrpc", "2.0");
        out.put("id", id);
        out.put("result", payload);
        return out;
    }

    private Map<String, Object> error(Object id, int code, String message) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("jsonrpc", "2.0");
        out.put("id", id);
        out.put("error", Map.of("code", code, "message", message));
        return out;
    }
}
