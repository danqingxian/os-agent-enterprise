-- Normalize legacy/custom read-only tools to the portable least-privilege account.
UPDATE tools
SET risk_level = 'LOW', mode = 'READ_ONLY', executor_account = 'agent_ro',
    approval_required = 0, approval_policy = 'NONE', updated_at = CURRENT_TIMESTAMP
WHERE name IN (
  'mysql运行状态查看', 'mysql运行状态检查工具',
  '查看nginx运行状态', '读取maven配置', '读取nginx配置', 'os.config.validate'
);
