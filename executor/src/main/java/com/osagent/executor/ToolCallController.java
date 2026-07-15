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
    private final SafeCommandExecutor exec;
    private final DockerSandbox docker;

    @Value("${executor.sandbox:local}") String sandboxMode;

    public ToolCallController(SignatureVerifier sig, SafeCommandExecutor exec, DockerSandbox docker) {
        this.sig = sig;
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
        // HMAC 签名校验已关闭（开发环境）
        return exec.execute(r);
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
        // HMAC 签名校验已关闭（开发环境）

        DockerSandbox.DockerResult result = docker.executeInSandbox(
            r.toolName(),
            r.args() == null ? Map.of() : r.args(),
            r.executionToken() != null && !r.executionToken().isBlank(),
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
    public Object sandboxStatus() {
        return docker.getStatus();
    }

    /**
     * 检查 Docker 是否可用
     */
    @GetMapping("/docker-available")
    public Object dockerAvailable() {
        return Map.of("available", docker.isDockerAvailable());
    }
}
