-- V2: user isolation indexes + conversation memory support
-- 用户隔离索引
CREATE INDEX idx_agent_sessions_user_id ON agent_sessions(user_id);
CREATE INDEX idx_agent_sessions_user_status ON agent_sessions(user_id, status);
CREATE INDEX idx_agent_messages_session_id ON agent_messages(session_id);
CREATE INDEX idx_agent_messages_session_created ON agent_messages(session_id, created_at);
CREATE INDEX idx_agent_runs_user_id ON agent_runs(user_id);
CREATE INDEX idx_agent_runs_session_id ON agent_runs(session_id);
CREATE INDEX idx_agent_runs_user_session ON agent_runs(user_id, session_id);

-- 会话记忆摘要列
ALTER TABLE agent_sessions ADD COLUMN memory_summary TEXT NULL COMMENT '对话记忆压缩摘要';
ALTER TABLE agent_sessions ADD COLUMN memory_token_count INT DEFAULT 0 COMMENT '记忆窗口内token数';
ALTER TABLE agent_sessions ADD COLUMN updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP;
