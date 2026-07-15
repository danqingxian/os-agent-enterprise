-- 向量记忆表：存储语义嵌入
CREATE TABLE IF NOT EXISTS vector_memory (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_id BIGINT COMMENT '会话ID',
    text TEXT NOT NULL COMMENT '记忆文本',
    type VARCHAR(32) DEFAULT 'diagnosis' COMMENT '记忆类型: diagnosis/tool_result/user_feedback',
    metadata_json TEXT COMMENT '元数据JSON',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_session (session_id),
    INDEX idx_type (type),
    INDEX idx_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='向量记忆表';

-- 智能体追踪表：记录ReAct循环每一步
CREATE TABLE IF NOT EXISTS agent_traces (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    trace_id VARCHAR(32) NOT NULL COMMENT '追踪ID',
    run_id BIGINT NOT NULL COMMENT '运行ID',
    session_id BIGINT COMMENT '会话ID',
    user_input TEXT COMMENT '用户输入',
    steps_json MEDIUMTEXT COMMENT '步骤JSON',
    status VARCHAR(16) DEFAULT 'STARTED' COMMENT '状态: STARTED/SUCCESS/FAILED',
    start_time TIMESTAMP NULL COMMENT '开始时间',
    end_time TIMESTAMP NULL COMMENT '结束时间',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_trace_id (trace_id),
    INDEX idx_run (run_id),
    INDEX idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='智能体追踪表';

-- 优化日志表：记录SelfOptimizer闭环反馈
CREATE TABLE IF NOT EXISTS optimization_logs (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    cycle INT NOT NULL COMMENT '优化周期',
    suggestions TEXT COMMENT '优化建议JSON',
    threshold_changes TEXT COMMENT '阈值变更JSON',
    applied_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_cycle (cycle),
    INDEX idx_applied (applied_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='优化日志表';
