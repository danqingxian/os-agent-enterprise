-- 知识沉淀表：存储从解决方案中提取的知识
CREATE TABLE IF NOT EXISTS knowledge_entries (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    title VARCHAR(255) NOT NULL COMMENT '知识标题',
    problem_pattern VARCHAR(500) NOT NULL COMMENT '问题模式/关键词',
    solution TEXT NOT NULL COMMENT '解决方案',
    category VARCHAR(64) NOT NULL COMMENT '分类: diagnosis/fix/prevention',
    source_type VARCHAR(32) NOT NULL COMMENT '来源: manual/auto',
    source_session_id VARCHAR(64) COMMENT '来源会话ID',
    source_node_id VARCHAR(64) COMMENT '来源节点ID',
    effectiveness_score DOUBLE DEFAULT 0.5 COMMENT '有效性评分 0-1',
    usage_count INT DEFAULT 0 COMMENT '使用次数',
    last_used_at TIMESTAMP NULL COMMENT '最后使用时间',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    INDEX idx_pattern (problem_pattern(100)),
    INDEX idx_category (category),
    INDEX idx_effectiveness (effectiveness_score DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识库条目表';

-- 知识使用记录表
CREATE TABLE IF NOT EXISTS knowledge_usage (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    knowledge_id BIGINT NOT NULL COMMENT '知识ID',
    session_id VARCHAR(64) NOT NULL COMMENT '会话ID',
    was_helpful BOOLEAN COMMENT '是否有帮助',
    feedback TEXT COMMENT '用户反馈',
    used_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '使用时间',
    INDEX idx_knowledge (knowledge_id),
    INDEX idx_session (session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识使用记录表';

-- 问题解决模式表：记录成功解决的问题模式
CREATE TABLE IF NOT EXISTS solution_patterns (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    problem_signature VARCHAR(255) NOT NULL COMMENT '问题签名/哈希',
    problem_description TEXT NOT NULL COMMENT '问题描述',
    symptoms TEXT COMMENT '症状列表JSON',
    root_cause TEXT COMMENT '根因分析',
    solution_steps TEXT NOT NULL COMMENT '解决步骤JSON',
    tools_used TEXT COMMENT '使用的工具JSON',
    time_to_resolve INT COMMENT '解决耗时(秒)',
    success BOOLEAN DEFAULT TRUE COMMENT '是否成功',
    node_id VARCHAR(64) COMMENT '节点ID',
    session_id VARCHAR(64) COMMENT '会话ID',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    UNIQUE KEY uk_signature (problem_signature),
    INDEX idx_success (success)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='解决方案模式表';
