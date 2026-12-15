-- ================================================
-- 补充 safety_policies 缺失列（兼容 MySQL 5.7+）
-- 解决策略管理页面数据为空的问题
-- ================================================

-- 1. 添加 description 字段
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE table_schema = DATABASE() AND table_name = 'safety_policies' AND column_name = 'description');
SET @sql = IF(@col_exists = 0, 'ALTER TABLE safety_policies ADD COLUMN description TEXT AFTER name', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2. 添加 trigger_count 字段（兜底：V17 动态 SQL 可能执行失败）
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE table_schema = DATABASE() AND table_name = 'safety_policies' AND column_name = 'trigger_count');
SET @sql = IF(@col_exists = 0, 'ALTER TABLE safety_policies ADD COLUMN trigger_count INT DEFAULT 0', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 3. 添加 blocked_count 字段（兜底：V17 动态 SQL 可能执行失败）
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE table_schema = DATABASE() AND table_name = 'safety_policies' AND column_name = 'blocked_count');
SET @sql = IF(@col_exists = 0, 'ALTER TABLE safety_policies ADD COLUMN blocked_count INT DEFAULT 0', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 4. 添加 hit_rate 字段
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE table_schema = DATABASE() AND table_name = 'safety_policies' AND column_name = 'hit_rate');
SET @sql = IF(@col_exists = 0, 'ALTER TABLE safety_policies ADD COLUMN hit_rate DECIMAL(5,2) DEFAULT 0', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 5. 添加 updated_at 字段
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE table_schema = DATABASE() AND table_name = 'safety_policies' AND column_name = 'updated_at');
SET @sql = IF(@col_exists = 0, 'ALTER TABLE safety_policies ADD COLUMN updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
