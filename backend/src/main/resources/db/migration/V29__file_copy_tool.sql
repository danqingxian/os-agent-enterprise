-- 新增文件复制工具。缺少它时，"把 A 复制为 B" 只能用 os.file.write 模拟，
-- 而 write 需要 content、参数解析又拿不到源文件内容，于是复制必然失败；
-- 若计划里还带着"复制后删除源文件"，就会出现源文件被删、副本没建出来的数据丢失。
INSERT INTO tools(name, version, title, description, category, risk_level, mode,
                  input_schema, output_schema, executor_account, approval_required, enabled, approval_policy, call_count, timeout)
SELECT 'os.file.copy', '1.0.0', '文件复制', '复制单个文件：读源→写目标→回读校验一步完成，任一环节失败不产生半成品',
       'file', 'MEDIUM', 'CHANGE_SAFE',
       '{"src":"required,source absolute path","dst":"required,target absolute path","overwrite":"boolean, default false"}',
       '{"type":"object","properties":{"status":{"type":"string"},"src":{"type":"string"},"dst":{"type":"string"},"path":{"type":"string"},"bytes":{"type":"integer"},"contentVerified":{"type":"boolean"}}}',
       'agent_ops', 1, TRUE, '需审批', 0, '30s'
WHERE NOT EXISTS (SELECT 1 FROM tools t WHERE t.name = 'os.file.copy');
