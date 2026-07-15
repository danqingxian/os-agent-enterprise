# 安全说明

- ToolCall 只接收 JSON，不接收 shell 字符串。
- Executor 使用固定模板和 `ProcessBuilder(List<String>)`。
- 高危动作必须产生审批单，审批后使用一次性 execution_token。
- CRITICAL 默认拒绝。
- 用户输入、日志、知识库片段和工具输出均视为不可信数据。
- 展示和审计均进行敏感信息脱敏。
- 最小权限账户：ops-agent、agent_ro、agent_ops。
