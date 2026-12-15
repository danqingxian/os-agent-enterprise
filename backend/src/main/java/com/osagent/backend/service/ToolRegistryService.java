package com.osagent.backend.service;

import com.osagent.backend.db.Db;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ToolRegistryService {
    private static final String TOOL_SELECT = "select id, name, title, category, risk_level as risk, "
            + "executor_account as account, approval_policy as approval, enabled as status, "
            + "call_count as calls, template, timeout, constraints, input_schema, output_schema, "
            + "DATE_FORMAT(updated_at, '%Y-%m-%d %H:%i') as updated from tools";

    private static final Map<String, CommandSpec> BUILTIN_COMMANDS = Map.ofEntries(
            javaTool("os.file.locate", "Java NIO: Files.walk({roots}) + PathMatcher({name|pattern|glob})"),
            javaTool("os.process.list", "Java API: ProcessHandle.allProcesses() + /proc/{pid}/status"),
            javaTool("os.process.zombie_scan", "Java /proc: 扫描 /proc/{pid}/stat，筛选进程状态 Z"),
            javaTool("os.net.ports", "Java /proc: 解析 /proc/net/tcp、tcp6、udp、udp6；PID 受限时回退 /usr/bin/sudo -n /usr/sbin/ss -H -lntup"),
            javaTool("os.disk.usage", "Java NIO: FileSystems.getDefault().getFileStores()"),
            javaTool("os.log.journal_query", "Java NIO: 读取可访问的 /var/log 日志；无可读平面日志时执行 /usr/bin/journalctl --no-pager -n {limit}"),
            javaTool("os.service.status", "Java NIO: 读取 systemd unit、PID 文件和 /proc cmdline 判断 {serviceName} 状态"),
            javaTool("os.file.compress", "Java NIO: ZipOutputStream({source} -> {target})"),
            javaTool("os.file.copy", "Java NIO: 复制单个文件并回读校验"),
        javaTool("os.file.openby", "Java /proc: 查询占用该文件的进程"),
        javaTool("os.file.delete", "Java NIO: Files.deleteIfExists({path})"),
            javaTool("os.file.rmtree", "Java NIO: Files.walk({path}) 逆序递归删除"),
            javaTool("os.file.write", "Java NIO: Files.writeString({path}, {content})，写入后回读并逐字校验"),
            javaTool("os.file.edit", "Java NIO: Files.readString({path}) -> 应用 edits -> 原子写回"),
            javaTool("os.bin.which", "Java NIO: 扫描 PATH 并检查 {name} 是否可执行"),
            javaTool("os.sys.memory", "Java NIO: 读取 /proc/meminfo"),
            javaTool("os.env.get", "Java API: System.getenv({name})"),
            javaTool("os.config.apply", "Java NIO: 备份 {path} -> 写入临时文件 -> Files.move(ATOMIC_MOVE)"),
            javaTool("os.config.replace", "Java NIO: Files.readString({path}) -> replace({search}, {replacement}) -> 原子写回"),
            javaTool("os.config.validate", "Java 解析器: 校验 {path} 的 XML / JSON / YAML / Properties 语法"),
            javaTool("os.config.restore", "Java NIO: Files.copy({backup}, {path}, REPLACE_EXISTING)"),
            javaTool("os.file.read", "Java NIO: Files.readString({path})"),
            javaTool("os.file.info", "Java NIO: Files.readAttributes({path}, BasicFileAttributes.class)"),
            javaTool("os.file.list", "Java NIO: Files.list({path})"),
            javaTool("os.file.du", "Java NIO: Files.walk({path}) 并累计文件大小"),
            javaTool("os.file.diff", "Java NIO: Files.readString({pathA}) 与 Files.readString({pathB}) 逐行比较"),
            javaTool("os.config.diff", "Java NIO: 当前配置与候选内容逐行比较"),
            javaTool("os.disk.find_large_files", "Java NIO: Files.walk({path}, {maxDepth})，筛选 size >= {minSizeMb}MB；path=/ 时安全展开 /var、/tmp、/home、/opt"),
            javaTool("os.system.users", "Java NIO: 读取 /etc/passwd 并解析用户、UID、GID、HOME、SHELL"),
            shellTool("os.nginx.test_config", "/usr/bin/sudo -n /usr/local/nginx/sbin/nginx -t（不存在时使用 /usr/bin/sudo -n /usr/sbin/nginx -t）"),
            shellTool("os.service.restart", "/usr/bin/sudo -n /bin/systemctl restart {serviceName}（QEMU 模式由 tool-proxy 代执行）"),
            shellTool("os.package.list", "/usr/bin/rpm -qa --last（Debian 系回退 /usr/bin/dpkg -l）"),
            shellTool("os.pkg.install", "/usr/bin/sudo -n /usr/bin/dnf install -y {pkg}（按系统回退 yum / apt-get）")
    );

    private final Db db;

    @Value("${app.safety.allowed-services:nginx,redis,opengauss,os-agent-backend,os-agent-executor,mysql,tomcat,node,grafana}")
    private String allowedServicesConfig;

    @Value("${app.safety.allowed-roots:/var/log,/var/tmp,/tmp,/opt/os-agent,/home}")
    private String allowedRootsConfig;

    public ToolRegistryService(Db db) {
        this.db = db;
    }

    public List<Map<String, Object>> list(Boolean enabled) {
        List<Map<String, Object>> rows = enabled == null
                ? db.list(TOOL_SELECT + " order by category,name")
                : db.list(TOOL_SELECT + " where enabled=? order by category,name", enabled);
        return rows.stream().map(this::describe).toList();
    }

    public Map<String, Object> get(String name) {
        Map<String, Object> row = db.opt("select * from tools where name=? and enabled=true order by version desc limit 1", name)
                .orElse(null);
        return row == null ? null : describe(row);
    }

    public Map<String, Object> describe(Map<String, Object> tool) {
        Map<String, Object> result = new LinkedHashMap<>(tool);
        String name = String.valueOf(tool.getOrDefault("name", ""));
        String template = tool.get("template") == null ? "" : String.valueOf(tool.get("template")).trim();
        CommandSpec builtin = BUILTIN_COMMANDS.get(name);

        if (builtin != null) {
            result.put("command_source", builtin.source());
            result.put("actual_command", builtin.command());
            result.put("command_note", builtin.source().equals("JAVA_NATIVE")
                    ? "该工具不启动 Shell；Executor 直接调用 Java/JDK 或读取 Linux 虚拟文件系统。花括号字段会在每次调用时替换为本次参数。"
                    : "Executor 根据当前系统和运行模式选择可用的命令路径；花括号字段会在每次调用时替换为本次参数。");
        } else if (name.startsWith("os.composite.") || (template.startsWith("{") && template.contains("\"composite\""))) {
            result.put("command_source", "COMPOSITE");
            result.put("actual_command", template.isBlank() ? "组合工具：按已配置步骤依次调用子工具" : template);
            result.put("command_note", "该工具由 Executor 编排多个子工具；展示内容是当前实际编排配置。每个子工具的实际执行方式可在对应工具详情中查看。");
        } else if (!template.isBlank()) {
            result.put("command_source", "DATABASE_TEMPLATE");
            result.put("actual_command", template);
            result.put("command_note", "该命令来自数据库中的当前工具模板；Executor 将其解析为参数数组，在固定系统 PATH 内解析首个可执行文件后通过 ProcessBuilder 直接执行，不启动 Shell。");
        } else {
            result.put("command_source", "UNCONFIGURED");
            result.put("actual_command", "未注册内置实现且未配置命令模板，Executor 将拒绝执行");
            result.put("command_note", "请为该工具配置受控命令模板，或在 Executor 中注册明确的内置实现。");
        }
        return result;
    }

    public List<String> allowedServices() {
        return Arrays.asList(allowedServicesConfig.split(","));
    }

    public List<String> allowedRoots() {
        return Arrays.asList(allowedRootsConfig.split(","));
    }

    private static Map.Entry<String, CommandSpec> javaTool(String name, String command) {
        return Map.entry(name, new CommandSpec("JAVA_NATIVE", command));
    }

    private static Map.Entry<String, CommandSpec> shellTool(String name, String command) {
        return Map.entry(name, new CommandSpec("BUILTIN_COMMAND", command));
    }

    private record CommandSpec(String source, String command) {
    }
}
