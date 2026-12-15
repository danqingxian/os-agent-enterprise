-- ================================================
-- 运行模式记录
-- 1. agent_runs 表补充 mode 字段（normal / smart / multi）
--    默认 'smart'：兼容历史 run（原 retry 固定走智能模式）
-- ================================================

SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE table_schema = DATABASE() AND table_name = 'agent_runs' AND column_name = 'mode');
SET @sql = IF(@col_exists = 0, 'ALTER TABLE agent_runs ADD COLUMN mode VARCHAR(16) NOT NULL DEFAULT ''smart'' AFTER raw_input', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
