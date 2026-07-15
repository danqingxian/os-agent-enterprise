package com.osagent.backend.service;

import com.osagent.backend.common.Jsons;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Service
public class ExecutorClient {

    private final WebClient web = WebClient.builder().build();

    @Value("${app.executor.base-url}") private String baseUrl;
    @Value("${app.executor.shared-secret}") private String secret;
    @Value("${app.executor.sandbox:local}") private String sandboxMode;

    /**
     * 执行工具调用。
     *
     * @param template 命令模板（用于 executor 未注册的工具，传 null 则仅用已注册工具）
     */
    public Map<String, Object> execute(Long runId, Long nodeId, String toolName, Map<String, Object> args, String token, boolean sandbox, String template) {
        String endpoint = (sandbox || "docker".equalsIgnoreCase(sandboxMode))
            ? "/internal/tool/execute-sandbox"
            : "/internal/tool/execute";

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("runId", runId);
        body.put("nodeId", nodeId);
        body.put("toolName", toolName);
        body.put("args", args);
        body.put("executionToken", token);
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

    /**
     * 检查 Docker 沙箱是否可用
     */
    public boolean isSandboxAvailable() {
        try {
            Object result = web.get()
                .uri(baseUrl + "/internal/tool/docker-available")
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
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("runId", 0L);
        body.put("nodeId", nodeId);
        body.put("toolName", toolName);
        body.put("args", args);
        body.put("executionToken", null);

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

    /**
     * 获取沙箱状态
     */
    public Map<String, Object> getSandboxStatus() {
        try {
            Object result = web.get()
                .uri(baseUrl + "/internal/tool/sandbox-status")
                .retrieve()
                .bodyToMono(Map.class)
                .block();
            return result instanceof Map m ? m : Map.of();
        } catch (Exception e) {
            return Map.of("error", e.getMessage());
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
