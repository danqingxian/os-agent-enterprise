-- V3: 升级 agent_runs 大文本列为 MEDIUMTEXT，避免工具执行结果超过 65KB TEXT 限制
ALTER TABLE agent_runs MODIFY COLUMN context_json MEDIUMTEXT;
ALTER TABLE agent_runs MODIFY COLUMN input_risk_json MEDIUMTEXT;
ALTER TABLE agent_runs MODIFY COLUMN intent_json MEDIUMTEXT;
ALTER TABLE agent_runs MODIFY COLUMN plan_json MEDIUMTEXT;
ALTER TABLE agent_runs MODIFY COLUMN final_answer MEDIUMTEXT;
