-- 智能体增强：长期记忆与学习系统

-- 学习记忆表：存储诊断模式和成功经验
CREATE TABLE IF NOT EXISTS learning_memory (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    pattern_fingerprint VARCHAR(255) NOT NULL,
    session_id BIGINT,
    sample_question VARCHAR(500),
    intent_type VARCHAR(32),
    target_objects_json TEXT,
    tools_used_json TEXT,
    success_count INT DEFAULT 0,
    hit_count INT DEFAULT 0,
    success_rate DECIMAL(5,4) DEFAULT 0.5,
    last_updated DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_fingerprint (pattern_fingerprint),
    INDEX idx_success_rate (success_rate DESC),
    INDEX idx_last_updated (last_updated)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 决策日志表：记录每次决策和结果
CREATE TABLE IF NOT EXISTS decision_logs (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_id BIGINT,
    run_id BIGINT,
    user_input VARCHAR(500),
    tools_used_json TEXT,
    solved BOOLEAN DEFAULT FALSE,
    decision_reason TEXT,
    context_json TEXT,
    recorded_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_session (session_id),
    INDEX idx_run (run_id),
    INDEX idx_recorded (recorded_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 执行记录表：工具执行效果追踪
CREATE TABLE IF NOT EXISTS execution_records (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id BIGINT,
    tool_name VARCHAR(128) NOT NULL,
    success BOOLEAN DEFAULT FALSE,
    duration_ms INT DEFAULT 0,
    output_length INT DEFAULT 0,
    error_message TEXT,
    recorded_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_tool (tool_name),
    INDEX idx_success (success),
    INDEX idx_recorded (recorded_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 指标历史表：扩展节点指标存储
CREATE TABLE IF NOT EXISTS metrics_history (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    node_id BIGINT NOT NULL,
    disk_usage_pct DECIMAL(6,2),
    mem_usage_pct DECIMAL(6,2),
    load_avg DECIMAL(6,2),
    process_count INT DEFAULT 0,
    established_conn INT DEFAULT 0,
    collected_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_node_time (node_id, collected_at),
    INDEX idx_disk (disk_usage_pct),
    INDEX idx_mem (mem_usage_pct)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 优化建议表：存储自我优化产生的结果
CREATE TABLE IF NOT EXISTS optimization_results (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    cycle INT NOT NULL,
    tool_analysis_json TEXT,
    strategy_analysis_json TEXT,
    threshold_adjustments_json TEXT,
    failed_patterns_json TEXT,
    suggestions_json TEXT,
    success BOOLEAN DEFAULT TRUE,
    error_message TEXT,
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_cycle (cycle DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 工具有效性表：追踪每个工具的成功率
CREATE TABLE IF NOT EXISTS tool_effectiveness (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tool_name VARCHAR(128) NOT NULL UNIQUE,
    success_count INT DEFAULT 0,
    total_count INT DEFAULT 0,
    success_rate DECIMAL(5,4) DEFAULT 0.5,
    avg_duration_ms INT DEFAULT 0,
    last_updated DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_rate (success_rate DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
