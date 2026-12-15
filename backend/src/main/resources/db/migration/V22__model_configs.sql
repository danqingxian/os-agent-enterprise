-- ================================================
-- 模型配置表：支持按数据库存储/管理自定义模型
-- 1. 内置默认模型（builtin=1）由应用启动时从 app.llm 配置种子化，不可删除
-- 2. 自定义模型（builtin=0）由管理员通过前端添加
-- ================================================

CREATE TABLE IF NOT EXISTS model_configs (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(64) NOT NULL COMMENT '模型标识，如 deepseek-chat',
    provider VARCHAR(32) NOT NULL COMMENT '供应商：deepseek/aliyun/openai/ollama/custom 等',
    base_url VARCHAR(255) NOT NULL DEFAULT '' COMMENT 'OpenAI 兼容接口地址',
    api_key VARCHAR(255) NOT NULL DEFAULT '' COMMENT 'API Key',
    context_window INT NOT NULL DEFAULT 32000 COMMENT '上下文窗口',
    model_type VARCHAR(16) NOT NULL DEFAULT 'chat' COMMENT 'chat/embedding/vision',
    enabled TINYINT(1) NOT NULL DEFAULT 1 COMMENT '是否启用',
    builtin TINYINT(1) NOT NULL DEFAULT 0 COMMENT '内置默认模型，不可删除',
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_model_name (name)
) COMMENT='模型配置';
