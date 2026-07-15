-- 指标历史表：存储系统指标历史数据
CREATE TABLE IF NOT EXISTS metrics_history (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    node_id VARCHAR(64) NOT NULL COMMENT '节点ID',
    metric_type VARCHAR(32) NOT NULL COMMENT '指标类型: cpu/memory/disk/network/load',
    metric_data JSON NOT NULL COMMENT '指标数据JSON',
    collected_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '采集时间',
    INDEX idx_node_type (node_id, metric_type),
    INDEX idx_collected_at (collected_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='指标历史表';

-- 基线配置表：存储动态阈值基线
CREATE TABLE IF NOT EXISTS metric_baseline (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    node_id VARCHAR(64) NOT NULL COMMENT '节点ID',
    metric_name VARCHAR(64) NOT NULL COMMENT '指标名称',
    baseline_value DOUBLE NOT NULL COMMENT '基线值',
    std_deviation DOUBLE DEFAULT 0 COMMENT '标准差',
    sample_count INT DEFAULT 0 COMMENT '样本数量',
    last_updated TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后更新时间',
    UNIQUE KEY uk_node_metric (node_id, metric_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='指标基线表';

-- 异常事件表：存储检测到的异常
CREATE TABLE IF NOT EXISTS anomaly_events (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    node_id VARCHAR(64) NOT NULL COMMENT '节点ID',
    metric_type VARCHAR(32) NOT NULL COMMENT '指标类型',
    metric_name VARCHAR(64) NOT NULL COMMENT '指标名称',
    current_value DOUBLE NOT NULL COMMENT '当前值',
    baseline_value DOUBLE NOT NULL COMMENT '基线值',
    deviation DOUBLE NOT NULL COMMENT '偏离程度(%)',
    severity VARCHAR(16) NOT NULL COMMENT '严重程度: warning/critical',
    status VARCHAR(16) DEFAULT 'active' COMMENT '状态: active/resolved/ignored',
    detected_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '检测时间',
    resolved_at TIMESTAMP NULL COMMENT '解决时间',
    INDEX idx_node_status (node_id, status),
    INDEX idx_detected_at (detected_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='异常事件表';
