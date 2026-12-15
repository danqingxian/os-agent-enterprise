-- ================================================
-- 优化索引和表结构（兼容 MySQL 5.7+）
-- ================================================

-- 1. 创建安全策略索引
SET @idx_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
    WHERE table_schema = DATABASE() AND table_name = 'safety_policies' AND index_name = 'idx_policies_enabled');
SET @sql = IF(@idx_exists = 0, 'CREATE INDEX idx_policies_enabled ON safety_policies(enabled)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 2. 创建会话消息索引
SET @idx_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
    WHERE table_schema = DATABASE() AND table_name = 'agent_messages' AND index_name = 'idx_messages_session');
SET @sql = IF(@idx_exists = 0, 'CREATE INDEX idx_messages_session ON agent_messages(session_id)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 3. 创建工具调用索引
SET @idx_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
    WHERE table_schema = DATABASE() AND table_name = 'tool_invocations' AND index_name = 'idx_invocations_run');
SET @sql = IF(@idx_exists = 0, 'CREATE INDEX idx_invocations_run ON tool_invocations(run_id)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 4. 创建决策日志索引
SET @idx_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
    WHERE table_schema = DATABASE() AND table_name = 'decision_logs' AND index_name = 'idx_decision_logs_time');
SET @sql = IF(@idx_exists = 0, 'CREATE INDEX idx_decision_logs_time ON decision_logs(recorded_at)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 5. 创建安全决策索引
SET @idx_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
    WHERE table_schema = DATABASE() AND table_name = 'safety_decisions' AND index_name = 'idx_safety_decisions_run');
SET @sql = IF(@idx_exists = 0, 'CREATE INDEX idx_safety_decisions_run ON safety_decisions(run_id)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 6. 创建审批订单索引
SET @idx_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
    WHERE table_schema = DATABASE() AND table_name = 'approval_orders' AND index_name = 'idx_approval_run');
SET @sql = IF(@idx_exists = 0, 'CREATE INDEX idx_approval_run ON approval_orders(run_id)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 7. 创建运行记录索引
SET @idx_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
    WHERE table_schema = DATABASE() AND table_name = 'agent_runs' AND index_name = 'idx_agent_runs_session');
SET @sql = IF(@idx_exists = 0, 'CREATE INDEX idx_agent_runs_session ON agent_runs(session_id)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 8. 创建指标历史复合索引
SET @idx_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
    WHERE table_schema = DATABASE() AND table_name = 'metrics_history' AND index_name = 'idx_metrics_node_time');
SET @sql = IF(@idx_exists = 0, 'CREATE INDEX idx_metrics_node_time ON metrics_history(node_id, collected_at)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ================================================
-- 添加安全策略统计字段（兼容 MySQL 5.7+）
-- ================================================

-- 9. 添加 trigger_count 字段
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE table_schema = DATABASE() AND table_name = 'safety_policies' AND column_name = 'trigger_count');
SET @sql = IF(@col_exists = 0, 'ALTER TABLE safety_policies ADD COLUMN trigger_count INT DEFAULT 0', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 10. 添加 blocked_count 字段
SET @col_exists = (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE table_schema = DATABASE() AND table_name = 'safety_policies' AND column_name = 'blocked_count');
SET @sql = IF(@col_exists = 0, 'ALTER TABLE safety_policies ADD COLUMN blocked_count INT DEFAULT 0', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ================================================
-- 创建指标预计算汇总表
-- ================================================

CREATE TABLE IF NOT EXISTS metrics_summary (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    node_id VARCHAR(64) NOT NULL,
    metric_type VARCHAR(32) NOT NULL,
    avg_value DOUBLE DEFAULT 0,
    std_value DOUBLE DEFAULT 0,
    max_value DOUBLE DEFAULT 0,
    min_value DOUBLE DEFAULT 0,
    sample_count INT DEFAULT 0,
    period_start DATETIME NOT NULL,
    period_end DATETIME NOT NULL,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_node_type_period (node_id, metric_type, period_start),
    INDEX idx_metrics_summary_time (period_start)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='指标预计算汇总表';

-- DataCleanupService 按应用配置定期清理指标，无需创建数据库事件或修改全局调度设置。
