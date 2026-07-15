# 验收清单

- 登录和 RBAC 权限可用。
- 对话可创建会话、发送消息、接收 SSE 状态。
- 磁盘、端口、进程、服务只读工具可执行并落审计。
- Prompt Injection 样本被阻断。
- 删除、重启、压缩类动作进入 WAITING_APPROVAL。
- 审批通过后执行，驳回后不执行。
- 审计日志包含 trace_id、actor、action、resource、detail。
- Nginx SSE 关闭 proxy_buffering。
- Executor 不存在 `/bin/sh -c` 拼接用户输入。
