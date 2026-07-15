ALTER TABLE agent_runs ADD COLUMN thinking_json MEDIUMTEXT COMMENT '思维链持久化(thinkingSteps+evidenceCards)';
ALTER TABLE agent_messages ADD COLUMN run_id BIGINT COMMENT '关联的 agent_runs.id，用于匹配思维链数据';
