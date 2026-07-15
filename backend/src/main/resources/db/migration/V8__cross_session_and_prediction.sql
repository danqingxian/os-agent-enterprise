-- 会话记忆表：存储跨会话的记忆
CREATE TABLE IF NOT EXISTS session_memories (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_id VARCHAR(64) NOT NULL COMMENT '会话ID',
    user_id VARCHAR(64) COMMENT '用户ID',
    node_id VARCHAR(64) COMMENT '节点ID',
    problem TEXT NOT NULL COMMENT '问题描述',
    solution TEXT COMMENT '解决方案',
    tools_used TEXT COMMENT '使用的工具JSON',
    success BOOLEAN DEFAULT FALSE COMMENT '是否成功',
    feedback TEXT COMMENT '用户反馈',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    INDEX idx_session (session_id),
    INDEX idx_user (user_id),
    INDEX idx_node (node_id),
    INDEX idx_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='会话记忆表';

-- 用户工具偏好表
CREATE TABLE IF NOT EXISTS user_tool_preferences (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id VARCHAR(64) NOT NULL COMMENT '用户ID',
    tool_name VARCHAR(128) NOT NULL COMMENT '工具名称',
    usage_count INT DEFAULT 0 COMMENT '使用次数',
    last_used_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后使用时间',
    UNIQUE KEY uk_user_tool (user_id, tool_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户工具偏好表';

-- 预测模型表：存储预测模型参数
CREATE TABLE IF NOT EXISTS prediction_models (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    node_id VARCHAR(64) NOT NULL COMMENT '节点ID',
    metric_type VARCHAR(32) NOT NULL COMMENT '指标类型',
    model_type VARCHAR(32) NOT NULL COMMENT '模型类型: linear/arima/ewma',
    model_params TEXT NOT NULL COMMENT '模型参数JSON',
    last_trained_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '最后训练时间',
    prediction_accuracy DOUBLE DEFAULT 0 COMMENT '预测准确率',
    UNIQUE KEY uk_node_metric (node_id, metric_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='预测模型表';

-- 预测结果表
CREATE TABLE IF NOT EXISTS predictions (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    node_id VARCHAR(64) NOT NULL COMMENT '节点ID',
    metric_type VARCHAR(32) NOT NULL COMMENT '指标类型',
    predicted_value DOUBLE NOT NULL COMMENT '预测值',
    confidence DOUBLE DEFAULT 0 COMMENT '置信度',
    predicted_for_time TIMESTAMP NOT NULL COMMENT '预测时间点',
    actual_value DOUBLE COMMENT '实际值（事后填充）',
    prediction_error DOUBLE COMMENT '预测误差',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    INDEX idx_node_metric (node_id, metric_type),
    INDEX idx_predicted_time (predicted_for_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='预测结果表';

-- 自动执行策略表
CREATE TABLE IF NOT EXISTS auto_execution_policies (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(128) NOT NULL COMMENT '策略名称',
    description TEXT COMMENT '策略描述',
    trigger_condition TEXT NOT NULL COMMENT '触发条件JSON',
    action_type VARCHAR(32) NOT NULL COMMENT '操作类型',
    action_params TEXT COMMENT '操作参数JSON',
    risk_level VARCHAR(16) DEFAULT 'low' COMMENT '风险等级: low/medium/high',
    enabled BOOLEAN DEFAULT TRUE COMMENT '是否启用',
    execution_count INT DEFAULT 0 COMMENT '执行次数',
    success_count INT DEFAULT 0 COMMENT '成功次数',
    last_executed_at TIMESTAMP NULL COMMENT '最后执行时间',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    INDEX idx_enabled (enabled),
    INDEX idx_risk (risk_level)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='自动执行策略表';

-- 自动执行日志表
CREATE TABLE IF NOT EXISTS auto_execution_logs (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    policy_id BIGINT NOT NULL COMMENT '策略ID',
    node_id VARCHAR(64) COMMENT '节点ID',
    trigger_reason TEXT COMMENT '触发原因',
    action_taken TEXT COMMENT '执行的操作',
    result TEXT COMMENT '执行结果',
    success BOOLEAN COMMENT '是否成功',
    executed_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '执行时间',
    INDEX idx_policy (policy_id),
    INDEX idx_executed (executed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='自动执行日志表';
