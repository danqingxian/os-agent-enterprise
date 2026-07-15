-- 为 knowledge_docs 添加处理进度字段
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'knowledge_docs' AND COLUMN_NAME = 'progress');
SET @stmt = IF(@col_exists = 0, 'ALTER TABLE knowledge_docs ADD COLUMN progress INT DEFAULT 0 COMMENT ''处理进度 0-100, -1表示失败''', 'SELECT ''progress already exists''');
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;
