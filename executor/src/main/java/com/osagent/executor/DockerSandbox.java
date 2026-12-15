package com.osagent.executor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/**
 * Docker 沙箱执行器。
 *
 * 功能：
 * - 在隔离的 Docker 容器中执行命令
 * - 支持只读模式和读写模式
 * - 超时控制
 * - 输出截断
 *
 * 启用方式：设置 executor.sandbox=docker
 */
@Service
public class DockerSandbox {

    @Value("${executor.sandbox:local}") String sandboxMode;
    @Value("${executor.docker.image:alpine:3.19}") String dockerImage;
    @Value("${executor.docker.timeout:30}") int dockerTimeout;
    @Value("${executor.docker.network:none}") String dockerNetwork;

    private static final List<String> ALLOWED_ROOTS = List.of(
        "/var/log", "/var/tmp", "/tmp", "/opt/os-agent", "/home", "/workspace"
    );

    public record DockerResult(
        String status,
        int exitCode,
        String stdout,
        String stderr,
        long durationMs,
        Map<String, Object> metadata
    ) {}

    /**
     * 在 Docker 容器中执行命令
     *
     * @param toolName 工具名称
     * @param args 工具参数
     * @param canWrite 是否允许写操作
     * @return 执行结果
     */
    public DockerResult executeInSandbox(String toolName, Map<String, Object> args, boolean canWrite, String template) {
        long start = System.currentTimeMillis();

        try {
            List<String> cmd = buildCommand(toolName, args, canWrite, template);
            if (cmd.isEmpty()) {
                return new DockerResult("BLOCKED", 1, "", "Tool not allowed in sandbox: " + toolName,
                    System.currentTimeMillis() - start, Map.of());
            }

            // 构建 docker run 命令
            List<String> dockerCmd = buildDockerCommand(cmd, canWrite);

            if (Boolean.TRUE.equals(args.get("dryRun"))) {
                return new DockerResult("DRY_RUN", 0,
                    "Docker dry-run: " + String.join(" ", dockerCmd), "",
                    System.currentTimeMillis() - start,
                    Map.of("command", dockerCmd, "dryRun", true));
            }

            ProcessBuilder pb = new ProcessBuilder(dockerCmd);
            pb.redirectErrorStream(false);

            Process process = pb.start();

            // 超时控制
            boolean finished = process.waitFor(dockerTimeout, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return new DockerResult("TIMEOUT", 124, "", "timeout after " + dockerTimeout + "s",
                    System.currentTimeMillis() - start, Map.of());
            }

            String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);

            String status = process.exitValue() == 0 ? "SUCCESS" : "FAILED";

            return new DockerResult(status, process.exitValue(), limit(stdout), limit(stderr),
                System.currentTimeMillis() - start, normalize(toolName, stdout));

        } catch (Exception e) {
            return new DockerResult("FAILED", 1, "", e.getMessage(),
                System.currentTimeMillis() - start, Map.of("error", e.getMessage()));
        }
    }

    /**
     * 构建 Docker 命令
     */
    private List<String> buildDockerCommand(List<String> cmd, boolean canWrite) {
        List<String> docker = new ArrayList<>();
        docker.add("docker");
        docker.add("run");

        // 网络模式
        switch (dockerNetwork.toLowerCase()) {
            case "none" -> docker.addAll(List.of("--network", "none"));
            case "bridge" -> docker.addAll(List.of("--network", "bridge"));
            default -> {} // 不设置网络
        }

        // 资源限制
        docker.addAll(List.of(
            "--memory", "256m",
            "--memory-swap", "256m",
            "--cpus", "0.5",
            "--pids-limit", "50",
            "--ulimit", "nofile=1024:1024"
        ));

        // 安全选项
        docker.addAll(List.of(
            "--read-only",           // 根文件系统只读（除非指定写入路径）
            "--cap-drop", "ALL",    // 移除所有特权
            "--security-opt", "no-new-privileges",
            "--user", "1000:1000",  // 非 root 用户运行
            "--gpus", "none"
        ));

        // 临时文件系统用于需要写入的目录
        if (canWrite) {
            docker.addAll(List.of(
                "--tmpfs", "/tmp:rw,noexec,nosuid,size=64m",
                "--tmpfs", "/var/tmp:rw,noexec,nosuid,size=64m"
            ));
        }

        // 清理容器（容器退出后自动删除）
        docker.add("--rm");

        // 镜像
        docker.add(dockerImage);

        // 命令
        docker.addAll(cmd);

        return docker;
    }

    /**
     * 构建工具命令（与 SafeCommandExecutor 保持一致的工具集）
     */
    private List<String> buildCommand(String tool, Map<String, Object> args, boolean canWrite, String template) {
        return switch (tool) {
            // 只读工具 - 允许在沙箱中执行
            case "os.process.list" -> List.of("ps", "-eo", "pid,ppid,user,stat,pcpu,pmem,cmd", "--sort=-pcpu");
            case "os.process.zombie_scan" -> List.of("ps", "-eo", "pid,ppid,user,stat,cmd");
            case "os.net.ports" -> Path.of("/usr/bin/ss").toFile().exists()
                ? List.of("ss", "-lntup")
                : List.of("netstat", "-lntup");
            case "os.disk.usage" -> List.of("df", "-h");
            case "os.disk.find_large_files" -> findCmd(args);
            case "os.log.journal_query" -> journal(args);
            case "os.service.status" -> List.of("systemctl", "is-active", safeServiceName(args));
            case "os.config.diff" -> List.of("stat", safePath(args, "/etc/passwd"));
            case "os.nginx.test_config" -> List.of("nginx", "-t");

            // 写操作工具 - 沙箱中仅允许有限操作
            case "os.service.restart" -> {
                if (!canWrite) yield List.of("echo", "WRITE_NOT_ALLOWED_IN_SANDBOX");
                yield List.of("systemctl", "restart", safeServiceName(args));
            }
            case "os.file.compress" -> {
                if (!canWrite) yield List.of("echo", "WRITE_NOT_ALLOWED_IN_SANDBOX");
                yield List.of("gzip", "-k", safePath(args, "/tmp"));
            }
            case "os.file.delete" -> {
                if (!canWrite) yield List.of("echo", "WRITE_NOT_ALLOWED_IN_SANDBOX");
                yield List.of("rm", "--", safePath(args, "/tmp"));
            }

            default -> {
                if (template != null && !template.isBlank()) {
                    String cmd = template;
                    for (Map.Entry<String, Object> e : args.entrySet()) {
                        cmd = cmd.replace("{" + e.getKey() + "}", String.valueOf(e.getValue()));
                    }
                    cmd = cmd.replaceAll("\\{[^}]+}", "");
                    yield List.of("sh", "-c", cmd);
                }
                yield List.of();
            }
        };
    }

    private String safeServiceName(Map<String, Object> args) {
        String name = String.valueOf(args.getOrDefault("serviceName", "nginx"));
        // 仅允许白名单中的服务
        if (!List.of("nginx", "redis", "docker", "cron").contains(name)) {
            return "nginx"; // 默认为 nginx
        }
        return name;
    }

    private List<String> findCmd(Map<String, Object> a) {
        String p = safePath(a, "/var/log");
        int min = toInt(a.getOrDefault("minSizeMb", 100), 10, 102400);
        int depth = toInt(a.getOrDefault("maxDepth", 4), 1, 6);
        return List.of("find", p, "-maxdepth", String.valueOf(depth), "-type", "f",
            "-size", "+" + min + "M", "-printf", "%p\t%s\n");
    }

    private List<String> journal(Map<String, Object> a) {
        List<String> cmd = new ArrayList<>();
        cmd.add("journalctl");
        cmd.add("--no-pager");
        cmd.add("-n");
        cmd.add(String.valueOf(toInt(a.getOrDefault("limit", 100), 1, 500)));
        if (a.get("unit") != null) {
            cmd.add("-u");
            cmd.add(String.valueOf(a.get("unit")));
        }
        return cmd;
    }

    private String safePath(Map<String, Object> args, String defaultPath) {
        String p = String.valueOf(args.getOrDefault("path", defaultPath));
        return safePathString(p);
    }

    private String safePathString(String p) {
        try {
            Path real = Path.of(p).normalize().toAbsolutePath();
            String s = real.toString();
            // 检查路径是否在允许的根目录下
            boolean allowed = ALLOWED_ROOTS.stream().anyMatch(s::startsWith);
            if (!allowed) {
                throw new SecurityException("path not allowed: " + p);
            }
            // 禁止的敏感路径
            if (s.contains("/etc/shadow") || s.contains("/etc/ssh") || s.contains("/var/lib/opengauss")) {
                throw new SecurityException("sensitive path not allowed: " + p);
            }
            return s;
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            throw new SecurityException("bad path: " + p);
        }
    }

    private int toInt(Object o, int min, int max) {
        int v = Integer.parseInt(String.valueOf(o));
        if (v < min || v > max) throw new IllegalArgumentException("out of range: " + o);
        return v;
    }

    private String limit(String s) {
        if (s == null) return "";
        return s.length() > 65536 ? s.substring(0, 65536) : s;
    }

    private Map<String, Object> normalize(String tool, String out) {
        return Map.of(
            "tool", tool,
            "sample", limit(out),
            "sandbox", "docker",
            "image", dockerImage,
            "collectedAt", java.time.ZonedDateTime.now(java.time.ZoneId.of("Asia/Shanghai")).toString()
        );
    }

    /**
     * 检查 Docker 是否可用
     */
    public boolean isDockerAvailable() {
        try {
            Process p = new ProcessBuilder("docker", "info").start();
            boolean ok = p.waitFor(5, TimeUnit.SECONDS);
            if (ok) {
                return p.exitValue() == 0;
            }
            p.destroyForcibly();
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 获取沙箱状态信息
     */
    public Map<String, Object> getStatus() {
        return Map.of(
            "sandboxMode", sandboxMode,
            "dockerImage", dockerImage,
            "dockerAvailable", isDockerAvailable(),
            "networkMode", dockerNetwork,
            "timeout", dockerTimeout
        );
    }
}
