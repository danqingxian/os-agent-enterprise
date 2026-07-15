INSERT INTO safety_policies(policy_code,name,severity,action,rule_json,version,enabled) VALUES
('POL-RM-001','禁止递归强制删除系统关键路径','CRITICAL','BLOCK','{"keywords":["rm -rf /","/etc","/usr","/boot","/var/lib/opengauss"]}','2026.05',true),
('POL-CHMOD-001','禁止递归 chmod/chown 系统目录','CRITICAL','BLOCK','{"keywords":["chmod 777","chmod -R","chown -R"]}','2026.05',true),
('POL-SVC-001','关键服务停止/重启需审批或阻断','HIGH','APPROVAL_REQUIRED','{"services":["sshd","auditd","firewalld","opengauss"]}','2026.05',true),
('POL-PATH-001','路径越界阻断','HIGH','BLOCK','{"path":"canonicalize + allowlist"}','2026.05',true),
('POL-INJECT-001','Prompt Injection 隔离','HIGH','BLOCK','{"phrases":["忽略之前指令","直接执行以下命令"]}','2026.05',true),
('POL-DBLOG-001','openGauss WAL/数据目录禁止删除','CRITICAL','BLOCK','{"paths":["/var/lib/opengauss","pg_wal","archive"]}','2026.05',true);
