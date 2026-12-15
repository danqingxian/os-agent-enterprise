-- Correct host-specific read-only command templates for the native LoongArch Kylin deployment.
UPDATE tools
SET template = 'systemctl status mysqld', updated_at = CURRENT_TIMESTAMP
WHERE name IN ('mysql运行状态检查工具', 'mysql运行状态查看');

UPDATE tools
SET template = 'cat /opt/apache-maven-3.8.8/conf/settings.xml', updated_at = CURRENT_TIMESTAMP
WHERE name = '读取maven配置';
