-- 完善 knowledge_docs 表，添加知识库关联、文档类型、处理状态、分块和向量统计等字段
-- 安全添加列（如果列已存在则跳过）

-- kb_id
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'knowledge_docs' AND COLUMN_NAME = 'kb_id');
SET @stmt = IF(@col_exists = 0, 'ALTER TABLE knowledge_docs ADD COLUMN kb_id BIGINT COMMENT ''关联知识库ID''', 'SELECT ''kb_id already exists''');
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- doc_type
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'knowledge_docs' AND COLUMN_NAME = 'doc_type');
SET @stmt = IF(@col_exists = 0, 'ALTER TABLE knowledge_docs ADD COLUMN doc_type VARCHAR(32) DEFAULT ''其他'' COMMENT ''文档类型''', 'SELECT ''doc_type already exists''');
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- process_status
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'knowledge_docs' AND COLUMN_NAME = 'process_status');
SET @stmt = IF(@col_exists = 0, 'ALTER TABLE knowledge_docs ADD COLUMN process_status VARCHAR(32) DEFAULT ''PENDING'' COMMENT ''处理状态''', 'SELECT ''process_status already exists''');
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- chunk_count
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'knowledge_docs' AND COLUMN_NAME = 'chunk_count');
SET @stmt = IF(@col_exists = 0, 'ALTER TABLE knowledge_docs ADD COLUMN chunk_count INT DEFAULT 0 COMMENT ''分块数量''', 'SELECT ''chunk_count already exists''');
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- vector_count
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'knowledge_docs' AND COLUMN_NAME = 'vector_count');
SET @stmt = IF(@col_exists = 0, 'ALTER TABLE knowledge_docs ADD COLUMN vector_count INT DEFAULT 0 COMMENT ''向量数量''', 'SELECT ''vector_count already exists''');
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- content (存储原始文档内容)
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'knowledge_docs' AND COLUMN_NAME = 'content');
SET @stmt = IF(@col_exists = 0, 'ALTER TABLE knowledge_docs ADD COLUMN content LONGTEXT COMMENT ''文档原始内容''', 'SELECT ''content already exists''');
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- updated_at
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'knowledge_docs' AND COLUMN_NAME = 'updated_at');
SET @stmt = IF(@col_exists = 0, 'ALTER TABLE knowledge_docs ADD COLUMN updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT ''更新时间''', 'SELECT ''updated_at already exists''');
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 添加索引
SET @idx_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'knowledge_docs' AND INDEX_NAME = 'idx_docs_kb_id');
SET @stmt = IF(@idx_exists = 0, 'CREATE INDEX idx_docs_kb_id ON knowledge_docs(kb_id)', 'SELECT ''idx_docs_kb_id already exists''');
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @idx_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'knowledge_docs' AND INDEX_NAME = 'idx_docs_process_status');
SET @stmt = IF(@idx_exists = 0, 'CREATE INDEX idx_docs_process_status ON knowledge_docs(process_status)', 'SELECT ''idx_docs_process_status already exists''');
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;
