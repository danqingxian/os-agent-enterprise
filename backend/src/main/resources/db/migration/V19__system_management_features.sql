-- ================================================
-- 系统管理功能真实化
-- 1. users 表补充 email / phone 字段（用户编辑与展示真实化）
-- ================================================

-- 1. 添加 email 字段
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE table_schema = DATABASE() AND table_name = 'users' AND column_name = 'email');
SET @sql = IF(@col_exists = 0, 'ALTER TABLE users ADD COLUMN email VARCHAR(128) DEFAULT NULL AFTER display_name', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2. 添加 phone 字段
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE table_schema = DATABASE() AND table_name = 'users' AND column_name = 'phone');
SET @sql = IF(@col_exists = 0, 'ALTER TABLE users ADD COLUMN phone VARCHAR(64) DEFAULT NULL AFTER email', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
