package com.osagent.backend.service;

import com.osagent.backend.common.Jsons;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;

@Service
public class ExecutorClient {

    private final WebClient web = WebClient.builder().build();
    private final ExecutionTokenService tokens;

    private final LegacyNodeBinding binding;

    public ExecutorClient(ExecutionTokenService tokens, LegacyNodeBinding binding) {
        this.binding = binding;
        this.tokens = tokens;
    }

    @Value("${app.executor.base-url}") private String baseUrl;
    @Value("${app.executor.shared-secret}") private String secret;
    @Value("${app.executor.sandbox:local}") private String sandboxMode;

    /**
     * 把审批凭证收窄成"只能执行这一次这一个动作"的一次性票据。
     * 在真正发起调用的位置派生，保证票据绑定的参数就是实际送到 Executor 的参数。
     */
    private String callToken(Long runId, String toolName, Map<String, Object> args, String grant) {
        if (grant == null || grant.isBlank()) return null;
        return tokens.deriveCall(grant, runId == null ? 0L : runId, toolName, args);
    }

    /**
     * 执行工具调用。
     *
     * @param template 命令模板（用于 executor 未注册的工具，传 null 则仅用已注册工具）
     */
    public Map<String, Object> execute(Long runId, Long nodeId, String toolName, Map<String, Object> args, String token, boolean sandbox, String template) {
        binding.requireManaged(nodeId);
        String endpoint = (sandbox || "docker".equalsIgnoreCase(sandboxMode))
            ? "/internal/tool/execute-sandbox"
            : "/internal/tool/execute";

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("runId", runId);
        body.put("nodeId", nodeId);
        body.put("toolName", toolName);
        body.put("args", args);
        body.put("executionToken", callToken(runId, toolName, args, token));
        body.put("template", (template != null && !template.isBlank()) ? template : null);

        String payload = Jsons.toJson(body);
        String signature = hmac(payload);

        return web.post()
            .uri(baseUrl + endpoint)
            .header("X-Agent-Signature", signature)
            .bodyValue(body)
            .retrieve()
            .bodyToMono(Map.class)
            .block();
    }

    /**
     * 执行工具调用（使用默认模式）
     */
    public Map<String, Object> execute(Long runId, Long nodeId, String toolName, Map<String, Object> args, String token) {
        return execute(runId, nodeId, toolName, args, token, false, null);
    }

    /** 需要流式日志的长时工具（安装/部署等），安装过程日志实时推送前端 */
    public static boolean isStreamingTool(String toolName) {
        return toolName != null && (toolName.contains("pkg.install") || toolName.contains("pkg.deploy"));
    }

    /**
     * 流式执行工具（长时任务专用）：异步启动 → 轮询日志 → 实时回调 logSink 推送 → 返回最终结果。
     * 执行器输出实时写入日志文件，此处按增量拉取转发给前端 SSE。
     */
    public Map<String, Object> executeStream(Long runId, Long nodeId, String toolName, Map<String, Object> args,
            String token, boolean sandbox, String template, Consumer<String> logSink) {
        binding.requireManaged(nodeId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("runId", runId);
        body.put("nodeId", nodeId);
        body.put("toolName", toolName);
        body.put("args", args);
        body.put("executionToken", callToken(runId, toolName, args, token));
        body.put("template", (template != null && !template.isBlank()) ? template : null);
        Map<String, Object> start;
        try {
            start = web.post()
                .uri(baseUrl + "/internal/tool/execute-async")
                .header("X-Agent-Signature", hmac(Jsons.toJson(body)))
                .bodyValue(body)
                .retrieve()
                .bodyToMono(Map.class)
                .block();
        } catch (Exception e) {
            return Map.of("status", "FAILED", "stdout", "", "stderr", "executor unreachable: " + e.getMessage(), "durationMs", 0);
        }
        if (start == null) return Map.of("status", "FAILED", "stdout", "", "stderr", "no response from executor", "durationMs", 0);
        if (start.get("error") != null) return Map.of("status", "FAILED", "stdout", "", "stderr", String.valueOf(start.get("error")), "durationMs", 0);
        // dryRun 预演直接返回
        if (Boolean.TRUE.equals(start.get("done"))) {
            return Map.of("status", start.getOrDefault("status", "DRY_RUN"), "exitCode", start.getOrDefault("exitCode", 0),
                "stdout", start.getOrDefault("stdout", ""), "stderr", String.valueOf(start.getOrDefault("stderr", "")),
                "durationMs", start.getOrDefault("durationMs", 0));
        }
        String taskId = String.valueOf(start.get("taskId"));
        long offset = 0;
        Map<String, Object> result = null;
        long deadline = System.currentTimeMillis() + 12 * 60 * 1000L; // 安装/部署最长 12 分钟
        while (System.currentTimeMillis() < deadline) {
            Map<String, Object> poll;
            try {
                poll = web.get()
                    .uri(baseUrl + "/internal/tool/log?taskId=" + taskId + "&offset=" + offset)
                    .header("X-Agent-Signature", hmac("log:" + taskId + ":" + offset))
                    .retrieve()
                    .bodyToMono(Map.class)
                    .block();
            } catch (Exception e) {
                sleep(600);
                continue;
            }
            if (poll != null) {
                Object lines = poll.get("lines");
                String ls = lines == null ? "" : String.valueOf(lines);
                if (!ls.isBlank() && logSink != null) {
                    try { logSink.accept(ls); } catch (Exception ignored) {}
                }
                Object off = poll.get("offset");
                if (off instanceof Number n) offset = n.longValue();
                if (Boolean.TRUE.equals(poll.get("done"))) { result = poll; break; }
            }
            sleep(600);
        }
        if (result == null) {
            return Map.of("status", "TIMEOUT", "stdout", "", "stderr", "安装/部署执行超过 12 分钟未完成，已停止跟踪", "durationMs", 0);
        }
        String stdout = String.valueOf(result.getOrDefault("stdout", ""));
        if (stdout.length() > 65536) stdout = stdout.substring(stdout.length() - 65536); // 仅保留尾部日志供智能体分析
        return Map.of("status", result.getOrDefault("status", "FAILED"), "exitCode", result.getOrDefault("exitCode", 0),
            "stdout", stdout, "stderr", String.valueOf(result.getOrDefault("stderr", "")),
            "durationMs", result.getOrDefault("durationMs", 0));
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    /**
     * 检查 Docker 沙箱是否可用
     */
    public boolean isSandboxAvailable() {
        try {
            Object result = web.get()
                .uri(baseUrl + "/internal/tool/docker-available")
                .header("X-Agent-Signature", hmac("docker:available"))
                .retrieve()
                .bodyToMono(Map.class)
                .block();
            return result instanceof Map m && Boolean.TRUE.equals(m.get("available"));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 直接执行工具（用于指标采集，无需 runId）
     */
    public Map<String, Object> executeDirect(Long nodeId, String toolName, Map<String, Object> args) {
        binding.requireManaged(nodeId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("runId", 0L);
        body.put("nodeId", nodeId);
        body.put("toolName", toolName);
        body.put("args", args);
        body.put("executionToken", null);
        body.put("template", null);

        String payload = Jsons.toJson(body);
        String signature = hmac(payload);

        return web.post()
            .uri(baseUrl + "/internal/tool/execute")
            .header("X-Agent-Signature", signature)
            .bodyValue(body)
            .retrieve()
            .bodyToMono(Map.class)
            .block();
    }

    public void requireManagedNode(Long nodeId) {
        binding.requireManaged(nodeId);
    }

    /**
     * 获取沙箱状态
     */
    public Map<String, Object> getSandboxStatus() {
        try {
            Object result = web.get()
                .uri(baseUrl + "/internal/tool/sandbox-status")
                .header("X-Agent-Signature", hmac("sandbox:status"))
                .retrieve()
                .bodyToMono(Map.class)
                .block(java.time.Duration.ofSeconds(5));
            return result instanceof Map m ? m : Map.of();
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    /** 查询执行器路径白名单（内置 + 动态规则） */
    public Map<String,Object> whitelistList() {
        try {
            Object result = web.get()
                .uri(baseUrl + "/internal/tool/whitelist")
                .header("X-Agent-Signature", hmac("whitelist:list"))
                .retrieve()
                .bodyToMono(Map.class)
                .block(java.time.Duration.ofSeconds(5));
            return result instanceof Map m ? m : Map.of();
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    /** 添加执行器动态白名单规则：read 默认开启，write 显式指定 */
    public Map<String,Object> whitelistAdd(String path, boolean write) {
        Map<String,Object> body = new LinkedHashMap<>();
        body.put("path", path);
        body.put("write", write);
        String payload = Jsons.toJson(body);
        try {
            return web.post()
                .uri(baseUrl + "/internal/tool/whitelist")
                .header("X-Agent-Signature", hmac(payload))
                .bodyValue(body)
                .retrieve()
                .bodyToMono(Map.class)
                .block();
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    /** 删除执行器动态白名单规则 */
    public Map<String,Object> whitelistRemove(String path) {
        try {
            return web.delete()
                .uri(baseUrl + "/internal/tool/whitelist?path=" + path)
                .header("X-Agent-Signature", hmac("whitelist:remove:" + path))
                .retrieve()
                .bodyToMono(Map.class)
                .block();
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
        }
    }

    /** 向宿主机 tool-proxy 添加工具白名单（QEMU 环境下"一键添加"后重试） */
    public Map<String,Object> proxyWhitelistAdd(String tool) {
        Map<String,Object> body = new LinkedHashMap<>();
        body.put("tool", tool);
        String payload = Jsons.toJson(body);
        try {
            return web.post()
                .uri(baseUrl + "/internal/tool/proxy-whitelist")
                .header("X-Agent-Signature", hmac(payload))
                .bodyValue(body)
                .retrieve()
                .bodyToMono(Map.class)
                .block();
        } catch (Exception e) {
            return Map.of("ok", false, "error", e.getMessage());
        }
    }

    private String hmac(String s) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
