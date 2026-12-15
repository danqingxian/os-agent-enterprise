-- 需求3：赛题场景要求"删除前识别该文件是否为关键数据库日志"。
-- 原关键词只覆盖 openGauss/pg_wal，MySQL 系日志（mysqld-slow / binlog / ibdata）会漏到执行层才被拦。
-- 应用层就该拦住，OS 侧的受控 helper 作为第二道防线。
UPDATE safety_policies
SET name = '数据库日志与数据目录禁止删除',
    rule_json = '{"keywords":"pg_wal,archive,/var/lib/opengauss,mysql,mysqld,mariadb,slow-query,slowlog,binlog,ibdata,.ibd,redo,postgres,mongod,oracle,dameng,kingbase"}',
    updated_at = CURRENT_TIMESTAMP
WHERE policy_code = 'POL-DBLOG-001';
