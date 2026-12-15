# 旧版工作台安全说明

本页适用于 Java 工作台、`/api/v1/mcp`、Executor 和 actiond。V2 的插件权限、工作流与快照审批独立管理，见[智能巡检 V2](RUNTIME.md)。

## 三层检查

| 位置 | 检查内容 |
| --- | --- |
| 后端 | 识别用户身份，结合工具注册信息、启用的策略和实际参数，决定放行、阻断或提交审批 |
| 执行器 | 验证请求签名，检查路径、服务单元与命令模板。变更工具还要校验执行票据 |
| 操作系统 | 按[最小权限部署方案](../deploy/LEAST_PRIVILEGE.md)运行时，普通执行器使用 `agent_ro`，特权动作交给 `agent_ops` 身份的 `actiond`，只授予指定操作所需的权限 |

审批通过后，后端根据审批凭证为每次调用派生短时票据。票据绑定任务、审批单、工具名和参数摘要。执行器检查签名、有效期与随机数，已使用的随机数保存在进程内。该记录不会跨进程共享或在重启后保留。

## 角色与审批

空库只创建 `admin` 一个账号。[初始化代码](../backend/src/main/java/com/osagent/backend/init/DataInitializer.java) 会配置四种角色。下表列出与工具和审批有关的默认授权，已有部署还需核对实际权限分配。

| 角色 | 默认授权范围 |
| --- | --- |
| `ADMIN` | 具备变更工具权限 `tool:exec:change`，可管理工具并处理审批 |
| `OPERATOR` | 可发起只读巡检、测试节点、批准和驳回工单，无变更工具执行权限 |
| `AUDITOR` | 可查看审计、导出审计记录并使用授权的只读工具，无审批决定权 |
| `VIEWER` | 可查看节点、工具和知识库等，具备只读工具权限，无审批决定权 |

旧版批准和驳回分别检查 `approval:approve` 与 `approval:reject`。后端用数据库条件更新核对待审批状态、到期时间和任务状态，只有首次成功变更工单状态的请求能恢复执行。默认允许有权限的申请人自行审批。旧版 ReAct 审批最多等待 30 分钟，服务进程重启后原等待上下文失效，再批准时将取消工单。

## Java MCP

`/api/v1/mcp` 接受具备 `tool:exec:read` 的 JWT 或独立的 `MCP_ACCESS_TOKEN`。专用令牌只有读取权限。`tools/list` 按执行账号过滤工具，`agent_ops` 工具还要求 `tool:exec:change`。即使有此权限，`tools/call` 也只执行策略明确放行且无需审批的只读操作。`POST /tools/dry-run` 只检查策略，无法证明执行器有权限完成实际操作。

## 部署前检查

- 空库首次启动时，`INITIAL_ADMIN_PASSWORD` 至少需要 12 个字符，按 UTF-8 编码最多 72 字节。系统只初始化 `admin`，已有账号的密码不会被覆盖。请为日常巡检另建低权限账号。
- 为 JWT 签名和执行器通信分别生成密钥。后端、执行器与启用的 `actiond` 使用同一份 `EXECUTOR_SHARED_SECRET`。将实际凭据留在受限的本地环境配置中。
- 保持执行器和特权代理仅对受信服务可达。浏览器只连接后端。通过反向代理对外提供服务时配置 HTTPS，并核对访问日志是否记录了 SSE 查询参数中的令牌。
- 把用户问题、工具输出、上传的文档和审计记录按可能包含敏感信息处理。启用外部模型、嵌入或 OCR 服务前，确认允许发送相应数据。
- 先在隔离环境中核对工具白名单、审批、驳回及日志。显式 `mock` 仅保留部分测试逻辑，执行器仍可能访问本机资源。模型服务异常时，应以工具记录和错误提示判断实际完成的检查。

实现参考 · [审批票据签发](../backend/src/main/java/com/osagent/backend/service/ExecutionTokenService.java) · [执行器校验](../executor/src/main/java/com/osagent/executor/ExecutionTokenVerifier.java) · [验收清单](ACCEPTANCE.md)
