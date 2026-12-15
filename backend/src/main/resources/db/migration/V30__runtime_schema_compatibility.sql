-- V5 已创建旧版 metrics_history，V6 的 CREATE TABLE IF NOT EXISTS 不会改变它。
-- 保留旧指标列及其数据，标记已有记录，允许新采样写入字符串节点 ID 和 JSON。
SET @changes = (
    SELECT CONCAT_WS(', ',
        IF(MAX(column_name = 'node_id' AND data_type = 'bigint'),
           'MODIFY COLUMN node_id VARCHAR(64) NOT NULL', NULL),
        IF(MAX(column_name = 'metric_type'), NULL,
           'ADD COLUMN metric_type VARCHAR(32) NOT NULL DEFAULT ''legacy'''),
        IF(MAX(column_name = 'metric_data'), NULL, 'ADD COLUMN metric_data JSON')
    )
    FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'metrics_history'
);
SET @sql = IF(@changes = '', 'SELECT 1', CONCAT('ALTER TABLE metrics_history ', @changes));
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 分层检索通过 parent_chunk_id 查找细粒度片段对应的粗粒度片段。
SET @changes = (
    SELECT CONCAT_WS(', ',
        IF(MAX(column_name = 'chunk_type'), NULL, 'ADD COLUMN chunk_type VARCHAR(32) DEFAULT ''fine'''),
        IF(MAX(column_name = 'parent_chunk_id'), NULL, 'ADD COLUMN parent_chunk_id BIGINT')
    )
    FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'knowledge_chunks'
);
SET @sql = IF(@changes = '', 'SELECT 1', CONCAT('ALTER TABLE knowledge_chunks ', @changes));
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'agent_runs' AND column_name = 'auto_diagnosis'
), 'SELECT 1', 'ALTER TABLE agent_runs ADD COLUMN auto_diagnosis BOOLEAN NOT NULL DEFAULT FALSE');
PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- DistributedTaskQueue 启动时注册实例，完成任务时会在任务正文后附加结果文本。
CREATE TABLE IF NOT EXISTS instance_heartbeats (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    instance_id VARCHAR(64) NOT NULL UNIQUE,
    host VARCHAR(255),
    started_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_heartbeat DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS distributed_tasks (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    task_type VARCHAR(128) NOT NULL,
    task_data MEDIUMTEXT,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    instance_id VARCHAR(64),
    retries INT NOT NULL DEFAULT 0,
    error_msg TEXT,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    claimed_at DATETIME,
    completed_at DATETIME,
    INDEX idx_pending_tasks (task_type, status, created_at),
    INDEX idx_claimed_tasks (instance_id, status, task_type, claimed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
