-- 修复 VectorMemory 缺失的列：vectors_blob 和 last_accessed
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'vector_memory' AND COLUMN_NAME = 'vectors_blob');
SET @stmt = IF(@col_exists = 0, 'ALTER TABLE vector_memory ADD COLUMN vectors_blob MEDIUMBLOB COMMENT ''向量二进制数据(256维float32)''', 'SELECT ''vectors_blob already exists''');
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'vector_memory' AND COLUMN_NAME = 'last_accessed');
SET @stmt = IF(@col_exists = 0, 'ALTER TABLE vector_memory ADD COLUMN last_accessed TIMESTAMP NULL DEFAULT NULL COMMENT ''最后访问时间''', 'SELECT ''last_accessed already exists''');
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 添加索引
SET @idx_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'vector_memory' AND INDEX_NAME = 'idx_last_accessed');
SET @stmt = IF(@idx_exists = 0, 'CREATE INDEX idx_last_accessed ON vector_memory(last_accessed)', 'SELECT ''idx_last_accessed already exists''');
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;
