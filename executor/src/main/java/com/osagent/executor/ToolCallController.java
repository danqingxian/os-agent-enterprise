package com.osagent.executor;

import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 工具调用控制器。
 *
 * 支持两种执行模式：
 * 1. local 模式（默认）：直接执行命令，通过 SafeCommandExecutor
 * 2. docker 沙箱模式：通过 DockerSandbox 在隔离容器中执行
 *
 * 沙箱模式启用：设置 executor.sandbox=docker
 */
@RestController
@RequestMapping("/internal/tool")
public class ToolCallController {

    private final SignatureVerifier sig;
    private final ExecutionTokenVerifier tokens;
    private final SafeCommandExecutor exec;
    private final DockerSandbox docker;

    @Value("${executor.sandbox:local}") String sandboxMode;

    public ToolCallController(SignatureVerifier sig, ExecutionTokenVerifier tokens, SafeCommandExecutor exec, DockerSandbox docker) {
        this.sig = sig;
        this.tokens = tokens;
        this.exec = exec;
        this.docker = docker;
    }

    /**
     * 执行工具调用（自动选择 local 或 docker 沙箱模式）
     */
    @PostMapping("/execute")
    public ToolCallResponse execute(
            @RequestHeader(value = "X-Agent-Signature", required = false) String signature,
            @Valid @RequestBody ToolCallRequest r) {
        sig.verify(signature, r);
        return exec.execute(r);
    }

    /**
     * 异步执行工具调用（用于安装/部署等长时任务）：立即返回 taskId，输出实时写入日志文件
     */
    @PostMapping("/execute-async")
    public Map<String,Object> executeAsync(
            @RequestHeader(value = "X-Agent-Signature", required = false) String signature,
            @Valid @RequestBody ToolCallRequest r) {
        sig.verify(signature, r);
        return exec.startAsync(r);
    }

    /**
     * 轮询异步任务日志：返回自 offset 起的新日志行；任务结束返回最终结果
     */
    @GetMapping("/log")
    public Map<String,Object> log(
            @RequestHeader(value = "X-Agent-Signature", required = false) String signature,
            @RequestParam String taskId,
            @RequestParam(defaultValue = "0") long offset) {
        sig.verifyPayload(signature, "log:" + taskId + ":" + offset);
        return exec.pollAsync(taskId, offset);
    }

    /**
     * 查询路径白名单（内置 + 动态规则），供管理界面展示
     */
    @GetMapping("/whitelist")
    public Map<String,Object> whitelist(
            @RequestHeader(value = "X-Agent-Signature", required = false) String signature) {
        sig.verifyPayload(signature, "whitelist:list");
        return exec.whitelistList();
    }

    /**
     * 添加动态白名单规则：read 默认开启，write 需显式指定（写权限更敏感）
     * body: {"path":"/usr/local/maven3.8/conf","write":true}
     */
    @PostMapping("/whitelist")
    public Map<String,Object> whitelistAdd(
            @RequestHeader(value = "X-Agent-Signature", required = false) String signature,
            @RequestBody Map<String,Object> body) {
        sig.verify(signature, body);
        return exec.whitelistAdd(
            String.valueOf(body.getOrDefault("path","")),
            Boolean.TRUE.equals(body.getOrDefault("write", false)));
    }

    /**
     * 删除动态白名单规则
     */
    @DeleteMapping("/whitelist")
    public Map<String,Object> whitelistRemove(
            @RequestHeader(value = "X-Agent-Signature", required = false) String signature,
            @RequestParam String path) {
        sig.verifyPayload(signature, "whitelist:remove:" + path);
        return exec.whitelistRemove(path);
    }

    /**
     * 向宿主机 tool-proxy 添加工具白名单（QEMU 环境下，命令模板类工具不在 proxy 白名单时由前端"一键添加"后重试）
     * body: {"tool":"查看nginx运行状态"}
     */
    @PostMapping("/proxy-whitelist")
    public Map<String,Object> proxyWhitelistAdd(
            @RequestHeader(value = "X-Agent-Signature", required = false) String signature,
            @RequestBody Map<String,Object> body) {
        sig.verify(signature, body);
        String tool = String.valueOf(body.getOrDefault("tool", ""));
        if (tool.isBlank()) return Map.of("ok", false, "error", "tool is required");
        return exec.proxyWhitelistAdd(tool);
    }

    /**
     * 在 Docker 沙箱中执行工具调用。
     *
     * 需要设置 X-Agent-Signature 头。
     * 当 executor.sandbox=docker 时自动路由到此方法。
     */
    @PostMapping("/execute-sandbox")
    public ToolCallResponse executeSandbox(
            @RequestHeader(value = "X-Agent-Signature", required = false) String signature,
            @Valid @RequestBody ToolCallRequest r) {
        sig.verify(signature, r);

        DockerSandbox.DockerResult result = docker.executeInSandbox(
            r.toolName(),
            r.args() == null ? Map.of() : r.args(),
            tokens.isValid(r.executionToken(), r.runId(), r.toolName(), r.args() == null ? Map.of() : r.args()),
            r.template()
        );

        return new ToolCallResponse(
            result.status(),
            result.exitCode(),
            result.stdout(),
            result.stderr(),
            result.durationMs(),
            result.metadata()
        );
    }

    /**
     * 获取沙箱状态信息
     */
    @GetMapping("/sandbox-status")
    public Object sandboxStatus(
            @RequestHeader(value = "X-Agent-Signature", required = false) String signature) {
        sig.verifyPayload(signature, "sandbox:status");
        return docker.getStatus();
    }

    /**
     * 检查 Docker 是否可用
     */
    @GetMapping("/docker-available")
    public Object dockerAvailable(
            @RequestHeader(value = "X-Agent-Signature", required = false) String signature) {
        sig.verifyPayload(signature, "docker:available");
        return Map.of("available", docker.isDockerAvailable());
    }
}
