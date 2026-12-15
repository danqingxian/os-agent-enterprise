-- 需求4 最小权限：把"运行时不再提权执行"的事实同步到工具注册表，保证应用层声明与 OS 层能力一致。

-- 1) 软件安装退化为变更单：不执行任何变更，因此不再标注为高危变更动作，也不需要审批。
UPDATE tools
SET title = '软件安装变更单', risk_level = 'MEDIUM', mode = 'READ_ONLY',
    executor_account = 'agent_ro', approval_required = 0, approval_policy = 'NONE',
    input_schema = '{"pkg":"required,space separated"}',
    updated_at = CURRENT_TIMESTAMP
WHERE name = 'os.pkg.install';

-- 2) 新增 lsof 受控等价工具：读 /proc/<pid>/fd 反查文件占用者，纯 Java、无需提权。
INSERT INTO tools(name, version, title, description, category, risk_level, mode,
                  input_schema, output_schema, executor_account, approval_required, enabled, approval_policy, call_count, timeout)
SELECT 'os.file.openby', '1.0.0', '文件占用进程查询', '反查哪些进程正持有指定文件（lsof 的受控等价）',
       'file', 'LOW', 'READ_ONLY',
       '{"path":"required,allowlisted absolute path"}',
       '{"type":"object","properties":{"status":{"type":"string"},"stdout":{"type":"string"},"holders":{"type":"integer"},"unreadableProcesses":{"type":"integer"},"path":{"type":"string"}}}',
       'agent_ro', 0, TRUE, 'NONE', 0, '10s'
WHERE NOT EXISTS (SELECT 1 FROM tools t WHERE t.name = 'os.file.openby');

-- 3) 服务类工具的参数说明改为带 .service 后缀的单元全名（sudoers/polkit 逐字匹配，裸名不命中白名单）。
UPDATE tools
SET input_schema = '{"serviceName":"allowlisted unit, e.g. nginx.service","dryRun":"boolean"}',
    updated_at = CURRENT_TIMESTAMP
WHERE name IN ('os.service.restart', 'os.service.status');
