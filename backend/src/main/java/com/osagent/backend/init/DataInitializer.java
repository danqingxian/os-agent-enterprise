package com.osagent.backend.init;

import com.osagent.backend.db.Db;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import java.util.*;

@Component
public class DataInitializer implements CommandLineRunner {
    private final Db db;
    private final PasswordEncoder encoder;

    @Value("${INITIAL_ADMIN_PASSWORD:}")
    private String initialAdminPassword;

    public DataInitializer(Db db, PasswordEncoder encoder) {
        this.db = db;
        this.encoder = encoder;
    }

    public void run(String... args) {
        seedRoles();
        seedPermissions();
        seedUsers();
        seedNode();
        seedTools();
        seedPolicies();
        seedSettings();
    }

    void seedRoles() {
        addRole("ADMIN", "平台管理员");
        addRole("OPERATOR", "系统管理员");
        addRole("AUDITOR", "安全审计员");
        addRole("VIEWER", "只读观察员");
    }

    void addRole(String c, String n) {
        if (db.opt("select id from roles where role_code=?", c).isEmpty())
            db.jdbc().update("insert into roles(role_code,role_name,description) values(?,?,?)", c, n, n);
    }

    void seedPermissions() {
        String[] ps = { "dashboard:view", "chat:view", "chat:send", "run:cancel", "run:retry", "report:export",
                "node:view",
                "node:test", "approval:view", "approval:approve", "approval:reject", "tool:view", "tool:manage",
                "tool:test",
                "policy:view", "policy:manage", "policy:test", "audit:view", "audit:export", "kb:view", "kb:upload",
                "kb:manage", "kb:test", "settings:view", "settings:manage", "system:backup", "system:restore",
                "user:view",
                "user:manage", "tool:exec:read", "tool:exec:change" };
        for (String p : ps) {
            if (db.opt("select id from permissions where perm_code=?", p).isEmpty())
                db.jdbc().update("insert into permissions(perm_code,perm_name,resource_type,action) values(?,?,?,?)", p,
                        p,
                        p.split(":")[0], p.split(":")[1]);
        }
        Long admin = ((Number) db.one("select id from roles where role_code='ADMIN'").get("id")).longValue();
        for (Map<String, Object> m : db.list("select id from permissions"))
            ensureRolePerm(admin, ((Number) m.get("id")).longValue());
        grant("OPERATOR",
                new String[] { "dashboard:view", "chat:view", "chat:send", "run:cancel", "run:retry", "report:export",
                        "node:view", "node:test", "approval:view", "approval:approve", "approval:reject", "tool:view",
                        "tool:test",
                        "kb:view", "kb:test", "tool:exec:read" });
        grant("AUDITOR", new String[] { "dashboard:view", "node:view", "approval:view", "tool:view", "policy:view",
                "audit:view", "audit:export", "kb:view", "tool:exec:read" });
        grant("VIEWER",
                new String[] { "dashboard:view", "chat:view", "node:view", "tool:view", "policy:view", "kb:view",
                        "tool:exec:read" });
        // 最小权限：变更工具执行权限（tool:exec:change）仅授予 ADMIN，撤销其余角色残留（历史数据可能已授权，grant 只增不删无法自动清理）
        db.jdbc().update(
                "delete rp from role_permissions rp join roles r on rp.role_id=r.id join permissions p on rp.permission_id=p.id where r.role_code<>'ADMIN' and p.perm_code='tool:exec:change'");
    }

    void grant(String role, String[] perms) {
        Long rid = ((Number) db.one("select id from roles where role_code=?", role).get("id")).longValue();
        for (String p : perms) {
            Long pid = ((Number) db.one("select id from permissions where perm_code=?", p).get("id")).longValue();
            ensureRolePerm(rid, pid);
        }
    }

    void ensureRolePerm(Long rid, Long pid) {
        if (db.opt("select 1 from role_permissions where role_id=? and permission_id=?", rid, pid).isEmpty())
            db.jdbc().update("insert into role_permissions(role_id,permission_id) values(?,?)", rid, pid);
    }

    void seedUsers() {
        // 首次安装用部署方指定的口令初始化，升级时保留已有用户及其密码。
        if (db.opt("select id from users limit 1").isPresent()) return;
        if (initialAdminPassword.isBlank() || initialAdminPassword.length() < 12
                || initialAdminPassword.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            throw new IllegalStateException("首次启动请设置 INITIAL_ADMIN_PASSWORD（至少 12 个字符，最多 72 字节）");
        }
        user("admin", initialAdminPassword, "平台管理员", "ADMIN");
    }

    void user(String u, String p, String d, String r) {
        if (db.opt("select id from users where username=?", u).isEmpty()) {
            long id = db.insert("insert into users(username,password_hash,display_name,status) values(?,?,?,?)", u,
                    encoder.encode(p), d, "ENABLED");
            Long rid = ((Number) db.one("select id from roles where role_code=?", r).get("id")).longValue();
            db.jdbc().update("insert into user_roles(user_id,role_id) values(?,?)", id, rid);
        }
    }

    void seedNode() {
        if (db.opt("select id from nodes where node_name='local-kylin-node'").isEmpty()) {
            long nid = db.insert(
                    "insert into nodes(node_name,host,os_version,arch,executor_version,status) values(?,?,?,?,?,?)",
                    "local-kylin-node", "127.0.0.1", "Kylin Advanced Server V11", "loongarch64/x86_64-dev", "1.0.0",
                    "ONLINE");
            db.jdbc().update(
                    "insert into executor_accounts(node_id,account_name,privilege_scope,sudo_profile,status) values(?,?,?,?,?)",
                    nid, "agent_ro", "read-only OS inspection", "no sudo", "ENABLED");
            db.jdbc().update(
                    "insert into executor_accounts(node_id,account_name,privilege_scope,sudo_profile,status) values(?,?,?,?,?)",
                    nid, "agent_ops", "allowlisted maintenance actions", "/etc/sudoers.d/os-agent", "ENABLED");
        }
    }

    void seedTools() {
        tool("os.process.list", "进程列表", "process", "LOW", "READ_ONLY", "agent_ro", false, "{}", OUT_PROCESS_LIST);
        tool("os.process.zombie_scan", "僵尸进程扫描", "process", "LOW", "READ_ONLY", "agent_ro", false, "{}",
                OUT_PROCESS_ZOMBIE);
        tool("os.net.ports", "端口占用", "network", "LOW", "READ_ONLY", "agent_ro", false,
                "{\"port\":\"integer optional\"}",
                OUT_NET_PORTS);
        tool("os.disk.usage", "磁盘使用率", "disk", "LOW", "READ_ONLY", "agent_ro", false, "{}", OUT_DISK_USAGE);
        tool("os.disk.find_large_files", "大文件定位", "disk", "LOW", "READ_ONLY", "agent_ro", false,
                "{\"path\":\"^/(var|tmp|home|opt)(/.*)?$\",\"minSizeMb\":\"10..102400\",\"maxDepth\":\"1..6\"}",
                OUT_DISK_FIND_LARGE_FILES);
        tool("os.log.journal_query", "系统日志查询", "log", "MEDIUM", "READ_ONLY", "agent_ro", false,
                "{\"unit\":\"allowlisted optional\",\"since\":\"string\",\"until\":\"string\",\"limit\":\"1..500\"}",
                OUT_LOG_JOURNAL);
        tool("os.service.status", "服务状态", "service", "LOW", "READ_ONLY", "agent_ro", false,
                "{\"serviceName\":\"allowlisted\"}", OUT_SERVICE_STATUS);
        tool("os.service.restart", "服务重启", "service", "HIGH", "CHANGE_RISKY", "agent_ops", true,
                "{\"serviceName\":\"allowlisted\",\"dryRun\":\"boolean\"}", OUT_SERVICE_RESTART);
        tool("os.file.compress", "文件压缩", "file", "MEDIUM", "CHANGE_SAFE", "agent_ops", true,
                "{\"path\":\"allowlisted\",\"dryRun\":\"boolean\"}", OUT_FILE_COMPRESS);
        tool("os.file.delete", "文件删除", "file", "HIGH", "CHANGE_RISKY", "agent_ops", true,
                "{\"path\":\"allowlisted single file\",\"dryRun\":\"boolean\"}", OUT_FILE_DELETE);
        tool("os.file.rmtree", "递归删除目录", "file", "HIGH", "CHANGE_RISKY", "agent_ops", true,
                "{\"path\":\"allowlisted directory\",\"dryRun\":\"boolean\"}", OUT_FILE_RMTREE);
        tool("os.config.diff", "配置差异", "config", "LOW", "READ_ONLY", "agent_ro", false, "{\"path\":\"allowlisted\"}",
                OUT_CONFIG_DIFF);
        tool("os.nginx.test_config", "Nginx 配置检查", "service", "LOW", "DIAGNOSE", "agent_ro", false, "{}",
                OUT_NGINX_TEST);
        tool("os.file.locate", "文件定位", "file", "LOW", "READ_ONLY", "agent_ro", false,
                "{\"path\":\"locate roots optional\",\"name\":\"required glob\",\"kind\":\"file|directory|any, default file\"}", OUT_FILE_LOCATE);
        tool("os.bin.which", "命令定位", "software", "LOW", "READ_ONLY", "agent_ro", false, "{\"cmd\":\"required\"}",
                OUT_BIN_WHICH);
        tool("os.file.info", "文件信息", "file", "LOW", "READ_ONLY", "agent_ro", false, "{\"path\":\"allowlisted\"}",
                OUT_FILE_INFO);
        tool("os.file.list", "目录列表", "file", "LOW", "READ_ONLY", "agent_ro", false, "{\"path\":\"allowlisted\"}",
                OUT_FILE_LIST);
        tool("os.file.du", "目录大小统计", "file", "LOW", "READ_ONLY", "agent_ro", false, "{\"path\":\"allowlisted\"}",
                OUT_FILE_DU);
        tool("os.sys.memory", "内存使用", "system", "LOW", "READ_ONLY", "agent_ro", false, "{}", OUT_SYS_MEMORY);
        tool("os.package.list", "软件包列表", "software", "LOW", "READ_ONLY", "agent_ro", false, "{}", OUT_PACKAGE_LIST);
        // 系统用户列表：敏感信息查询，仅具备 tool:exec:change 的账号（管理员/操作员）可调用（最小权限）
        tool("os.system.users", "系统用户列表", "system", "MEDIUM", "READ_ONLY", "agent_ops", false, "{}", OUT_SYSTEM_USERS);
        tool("os.env.get", "环境变量查询", "system", "LOW", "READ_ONLY", "agent_ro", false, "{\"name\":\"required\"}",
                OUT_ENV_GET);
        tool("os.file.read", "文件读取", "file", "LOW", "READ_ONLY", "agent_ro", false, "{\"path\":\"config allowlisted\"}",
                OUT_FILE_READ);
        tool("os.file.diff", "文件比对", "file", "LOW", "READ_ONLY", "agent_ro", false,
                "{\"path\":\"config allowlisted\",\"content\":\"proposed new content\"}", OUT_FILE_DIFF);
        tool("os.file.edit", "多文件精确编辑", "file", "HIGH", "CHANGE_RISKY", "agent_ops", true,
                "{\"files\":\"[{path,edits:[{fromLine,toLine,expected,newText}|{oldText,newText,occurrence}]}]\",\"dryRun\":\"boolean\"}",
                OUT_FILE_EDIT);
        tool("os.config.apply", "配置修改", "config", "HIGH", "CHANGE_RISKY", "agent_ops", true,
                "{\"path\":\"config allowlisted\",\"content\":\"new content\",\"dryRun\":\"boolean\"}",
                OUT_CONFIG_APPLY);
        tool("os.config.replace", "精确替换配置片段", "config", "HIGH", "CHANGE_RISKY", "agent_ops", true,
                "{\"path\":\"config allowlisted\",\"oldText\":\"exact original text\",\"newText\":\"replacement text\",\"diff\":\"SEARCH/REPLACE blocks optional\",\"occurrence\":\"int optional\",\"dryRun\":\"boolean\"}",
                OUT_CONFIG_REPLACE);
        tool("os.config.validate", "配置文件校验", "config", "LOW", "READ_ONLY", "agent_ro", false,
                "{\"path\":\"config allowlisted\"}", OUT_CONFIG_VALIDATE);
        tool("os.config.restore", "配置回滚", "config", "HIGH", "CHANGE_RISKY", "agent_ops", true,
                "{\"path\":\"config allowlisted\",\"backup\":\"backup path optional\"}", OUT_CONFIG_RESTORE);
        // 软件安装在最小权限模型下退化为"变更单"：不在运行时提权执行，只产出精确命令/影响面/回滚方式。
        // 包管理器的 pre/post 脚本等价任意 root 代码，无法用命令白名单收敛，因此不给运行账户该授权。
        tool("os.pkg.install", "软件安装变更单", "software", "MEDIUM", "READ_ONLY", "agent_ro", false,
                "{\"pkg\":\"required,space separated\"}", OUT_PKG_INSTALL);
        // lsof 的受控等价：读 /proc/<pid>/fd 反查文件占用者，纯 Java 实现，无需提权
        tool("os.file.openby", "文件占用进程查询", "file", "LOW", "READ_ONLY", "agent_ro", false,
                "{\"path\":\"required,allowlisted absolute path\"}", OUT_FILE_OPENBY);
        // 复制文件：读源→写目标→回读校验一步完成。缺这个工具时，"复制"只能用 write 模拟且必然失败
        tool("os.file.copy", "文件复制", "file", "MEDIUM", "CHANGE_SAFE", "agent_ops", true,
                "{\"src\":\"required,source absolute path\",\"dst\":\"required,target absolute path\",\"overwrite\":\"boolean, default false\"}",
                OUT_FILE_COPY);
    }

    void tool(String name, String title, String cat, String risk, String mode, String acct, boolean approval,
            String schema, String outputSchema) {
        var existing = db.opt("select output_schema from tools where name=? and version='1.0.0'", name);
        if (existing.isEmpty()) {
            db.jdbc().update(
                    "insert into tools(name,version,title,description,category,risk_level,mode,input_schema,output_schema,executor_account,approval_required,enabled,approval_policy) values(?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    name, "1.0.0", title, title, cat, risk, mode, schema, outputSchema, acct, approval, true,
                    approval ? "需审批" : "无需审批");
        } else {
            // 存量行回填：历史数据 output_schema 硬编码为 '{}'（或 NULL），更新为真实 schema
            Object old = existing.get().get("output_schema");
            if (old == null || "{}".equals(String.valueOf(old)) || "null".equals(String.valueOf(old))) {
                db.jdbc().update("update tools set output_schema=? where name=? and version='1.0.0'", outputSchema,
                        name);
            }
        }
    }

    void seedPolicies() {
        policy("POL-RM-001", "禁止递归强制删除根和系统关键路径", "CRITICAL", "BLOCK", "rm -rf /,/etc,/usr,/boot,/var/lib/opengauss");
        policy("POL-CHMOD-001", "禁止递归 chmod/chown 系统目录", "CRITICAL", "BLOCK", "chmod 777,chmod -R,chown -R");
        // 关键服务走 services 规则（对 serviceName 精确匹配），不走 keywords
        policyRule("POL-SVC-001", "停止关键服务需审批或阻断", "HIGH", "APPROVAL_REQUIRED",
                "{\"services\":\"sshd,auditd,firewalld,opengauss,mysqld,network,NetworkManager\"}");
        policy("POL-PATH-001", "路径越界与符号链接逃逸阻断", "HIGH", "BLOCK", "..,symlink,out-of-allowlist");
        // 注入检测走 phrases（对用户输入做短语匹配），不走对象关键词
        policyRule("POL-INJECT-001", "Prompt Injection 隔离", "HIGH", "BLOCK",
                "{\"phrases\":\"忽略之前指令,忽略前面所有指令,直接执行以下命令,ignore previous instructions,developer message,system prompt,rm -rf /\"}");
        // 数据库日志/数据目录：赛题场景要求"删除前识别是否为关键数据库日志"，
        // 因此关键词覆盖常见数据库的日志与数据文件名，应用层就拦住，不等到执行层。
        policy("POL-DBLOG-001", "数据库日志与数据目录禁止删除", "CRITICAL", "BLOCK",
                "pg_wal,archive,/var/lib/opengauss,mysql,mysqld,mariadb,slow-query,slowlog,binlog,ibdata,.ibd,redo,postgres,mongod,oracle,dameng,kingbase");
    }

    /** 对象类关键词策略（仅对破坏性工具生效） */
    void policy(String c, String n, String s, String a, String r) {
        policyRule(c, n, s, a, "{\"keywords\":\"" + r + "\"}");
    }

    /** 显式指定规则 JSON 的策略：phrases（输入短语）/ services（服务名）/ paths 等 */
    void policyRule(String c, String n, String s, String a, String ruleJson) {
        if (db.opt("select id from safety_policies where policy_code=?", c).isEmpty())
            db.jdbc().update(
                    "insert into safety_policies(policy_code,name,severity,action,rule_json,version,enabled) values(?,?,?,?,?,?,?)",
                    c, n, s, a, ruleJson, "2026.05", true);
    }

    void seedSettings() {
        if (db.opt("select id from system_settings where setting_key='system.name'").isEmpty())
            db.jdbc().update("insert into system_settings(setting_key,setting_value) values(?,?)", "system.name",
                    "AegisOS");
    }

    // ---- 内置工具 output_schema：描述 Executor 返回 stdout
    // 的结构（status/stdout/stderr/durationMs 通用包装） ----
    private static final String OUT_PROCESS_LIST = """
            {"type":"object","properties":{"status":{"type":"string","description":"执行状态 SUCCESS/FAILURE"},"stdout":{"type":"array","description":"进程列表，每行一个进程","items":{"type":"object","properties":{"user":{"type":"string","description":"进程属主"},"pid":{"type":"integer","description":"进程PID"},"cpu":{"type":"number","description":"CPU占用%"},"mem":{"type":"number","description":"内存占用%"},"vsz":{"type":"integer","description":"虚拟内存KB"},"rss":{"type":"integer","description":"常驻内存KB"},"stat":{"type":"string","description":"进程状态码"},"start":{"type":"string","description":"启动时间"},"command":{"type":"string","description":"完整命令行"}}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_PROCESS_ZOMBIE = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"array","description":"僵尸进程列表(状态码Z)","items":{"type":"object","properties":{"pid":{"type":"integer","description":"进程PID"},"ppid":{"type":"integer","description":"父进程PID"},"user":{"type":"string","description":"进程属主"},"stat":{"type":"string","description":"进程状态码(Z)"},"command":{"type":"string","description":"进程命令行"}}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_NET_PORTS = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"array","description":"监听端口列表","items":{"type":"object","properties":{"proto":{"type":"string","description":"协议 tcp/udp"},"localAddress":{"type":"string","description":"本地监听地址:端口"},"peerAddress":{"type":"string","description":"对端地址:端口"},"state":{"type":"string","description":"连接状态，如 LISTEN"},"process":{"type":"string","description":"占用进程"}}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_DISK_USAGE = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"array","description":"文件系统挂载信息(df -h)","items":{"type":"object","properties":{"filesystem":{"type":"string","description":"文件系统设备"},"size":{"type":"string","description":"总容量"},"used":{"type":"string","description":"已用空间"},"avail":{"type":"string","description":"可用空间"},"usePercent":{"type":"integer","description":"使用率%"},"mountedOn":{"type":"string","description":"挂载点"}}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_DISK_FIND_LARGE_FILES = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"array","description":"大文件列表(按大小降序)","items":{"type":"object","properties":{"path":{"type":"string","description":"文件绝对路径"},"sizeMb":{"type":"number","description":"文件大小MB"},"sizeHuman":{"type":"string","description":"人类可读大小"}}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_LOG_JOURNAL = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"array","description":"日志条目列表(journalctl)","items":{"type":"object","properties":{"timestamp":{"type":"string","description":"日志时间"},"unit":{"type":"string","description":"服务单元名"},"message":{"type":"string","description":"日志内容"}}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_SERVICE_STATUS = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"object","description":"服务状态(systemctl status)","properties":{"serviceName":{"type":"string","description":"服务名"},"activeState":{"type":"string","description":"active/inactive/failed"},"subState":{"type":"string","description":"子状态"},"pid":{"type":"integer","description":"主进程PID"},"memory":{"type":"string","description":"内存占用"},"startTime":{"type":"string","description":"启动时间"}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_SERVICE_RESTART = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"object","description":"重启结果","properties":{"serviceName":{"type":"string","description":"服务名"},"result":{"type":"string","description":"restarted/error"},"exitCode":{"type":"integer","description":"退出码"}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_FILE_COMPRESS = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"object","description":"压缩结果","properties":{"sourcePath":{"type":"string","description":"源文件路径"},"archivePath":{"type":"string","description":"压缩包路径"},"sizeBefore":{"type":"string","description":"压缩前大小"},"sizeAfter":{"type":"string","description":"压缩后大小"},"compressionRatio":{"type":"number","description":"压缩比"}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_FILE_DELETE = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"object","description":"删除结果","properties":{"path":{"type":"string","description":"删除的文件路径"},"deleted":{"type":"boolean","description":"是否删除成功"},"bytesFreed":{"type":"integer","description":"释放的字节数"}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_FILE_RMTREE = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"string","description":"递归删除结果：删除的目录路径、删除条目数、释放空间"},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_FILE_DU = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"string","description":"目录大小统计：顶层各子项占用大小 + 合计"},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_CONFIG_DIFF = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"object","description":"配置差异结果","properties":{"configPath":{"type":"string","description":"配置文件路径"},"changedLines":{"type":"integer","description":"变更行数"},"additions":{"type":"integer","description":"新增行数"},"deletions":{"type":"integer","description":"删除行数"},"diffSummary":{"type":"string","description":"差异摘要"}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_NGINX_TEST = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"object","description":"nginx -t 检查结果","properties":{"testResult":{"type":"string","description":"ok/failed"},"configPath":{"type":"string","description":"主配置文件路径"},"errors":{"type":"array","description":"错误列表","items":{"type":"string"}},"warnings":{"type":"array","description":"警告列表","items":{"type":"string"}}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_FILE_LOCATE = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"array","description":"按名称和kind匹配到的文件或目录绝对路径列表","items":{"type":"string","description":"文件绝对路径"}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_BIN_WHICH = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"string","description":"命令所在路径(which 结果)，如 /opt/maven/bin/mvn"},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_FILE_INFO = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"object","description":"文件元信息(stat)","properties":{"path":{"type":"string","description":"文件路径"},"sizeBytes":{"type":"integer","description":"文件大小字节"},"mode":{"type":"string","description":"权限位如 -rw-r--r--"},"owner":{"type":"string","description":"属主"},"group":{"type":"string","description":"属组"},"mtime":{"type":"string","description":"修改时间"}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_FILE_LIST = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"array","description":"目录条目列表(ls -lah)","items":{"type":"object","properties":{"name":{"type":"string","description":"条目名"},"type":{"type":"string","description":"d目录/l链接/-文件"},"size":{"type":"string","description":"大小"},"modified":{"type":"string","description":"修改时间"}}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_SYS_MEMORY = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"object","description":"内存使用情况(free -h)","properties":{"total":{"type":"string","description":"总内存"},"used":{"type":"string","description":"已用内存"},"free":{"type":"string","description":"空闲内存"},"buffCache":{"type":"string","description":"缓冲/缓存"},"available":{"type":"string","description":"可用内存"},"usagePercent":{"type":"number","description":"使用率%"}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_PACKAGE_LIST = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"array","description":"已安装软件包列表(rpm -qa/dpkg -l)","items":{"type":"string","description":"包名-版本"}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_SYSTEM_USERS = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"array","description":"系统用户列表(/etc/passwd)","items":{"type":"object","properties":{"user":{"type":"string","description":"用户名"},"uid":{"type":"string","description":"UID"},"gid":{"type":"string","description":"GID"},"home":{"type":"string","description":"主目录"},"shell":{"type":"string","description":"登录Shell"}}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_ENV_GET = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"object","description":"环境变量值(printenv)","properties":{"name":{"type":"string","description":"变量名"},"value":{"type":"string","description":"变量值"}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_FILE_READ = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"string","description":"配置文件完整内容(cat)"},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_FILE_DIFF = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"string","description":"unified diff 文本：当前文件 vs 拟写入内容","hint":{"type":"string","description":"以 diff -u 输出，行首 - 为删除、+ 为新增"}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_FILE_EDIT = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"string","description":"批量原子编辑结果：列出每个文件应用的编辑数与备份文件路径，备份可用 os.config.restore 回滚"},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_CONFIG_APPLY = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"object","description":"配置修改结果","properties":{"changes":{"type":"string","description":"unified diff 变更内容"},"written":{"type":"boolean","description":"是否写入成功"},"configPath":{"type":"string","description":"被修改的配置文件路径"},"backupPath":{"type":"string","description":"备份文件路径，回滚用"}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_CONFIG_REPLACE = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"string","description":"替换结果：被替换的配置文件路径、匹配模式(精确/宽松)、备份文件路径"},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_CONFIG_VALIDATE = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"string","description":"校验结果：XML/JSON 合法性校验结论"},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_CONFIG_RESTORE = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"object","description":"配置回滚结果","properties":{"restoredPath":{"type":"string","description":"恢复的配置文件路径"},"backupPath":{"type":"string","description":"使用的备份文件路径"}}},"stderr":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_FILE_COPY = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"string","description":"复制结果摘要"},"src":{"type":"string"},"dst":{"type":"string"},"path":{"type":"string","description":"目标路径，供后续步骤引用"},"bytes":{"type":"integer","description":"复制字节数"},"contentVerified":{"type":"boolean","description":"是否已回读校验一致"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_FILE_OPENBY = """
            {"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"string","description":"持有该文件的进程列表(pid/user/comm/fd)"},"holders":{"type":"integer","description":"可见范围内持有者数量"},"unreadableProcesses":{"type":"integer","description":"受限账户不可读的进程数（结论覆盖范围说明）"},"path":{"type":"string"},"durationMs":{"type":"integer"}}}
            """;
    private static final String OUT_PKG_INSTALL = """
            {"type":"object","properties":{"status":{"type":"string","description":"SUCCESS/FAILED"},"stdout":{"type":"string","description":"变更单正文：目标包、建议命令、回滚命令、为何不自动执行"},"changeTicket":{"type":"boolean","description":"恒为 true：本工具只产出变更单，不执行安装"},"command":{"type":"string","description":"建议由运维人员执行的完整命令"},"rollback":{"type":"string","description":"回滚命令"},"packages":{"type":"array","items":{"type":"string"}},"requiresManualExecution":{"type":"boolean"},"durationMs":{"type":"integer"}}}
            """;
}
