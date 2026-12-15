# 旧版工作台 API 速查

[智能巡检 V2](RUNTIME.md) 与旧版共用 JWT。新版浏览器接口使用 `/api/v1/runtime/*`，直接返回 JSON、SSE 或 Markdown，错误使用非 2xx 状态和 `detail` 字段。下文以旧版 Java 接口为主。

本地后端默认地址为 `http://127.0.0.1:19090/api/v1`。下表省略此前缀，完整路由见 [控制器目录](../backend/src/main/java/com/osagent/backend/controller/)。

## 登录与自检

1. 启动时等待 `GET /actuator/health/readiness` 返回 `"status":"UP"`，确认应用初始化完成且数据库与 Redis 可用。日常查看整体健康状态可用 `GET /actuator/health`。
2. 向 `POST /auth/login` 提交 JSON 字段 `username` 和 `password`。空库首次启动时，`admin` 的密码由 `INITIAL_ADMIN_PASSWORD` 设置。
3. 从响应中取出 `data.token`，后续请求携带 `Authorization: Bearer <JWT>`。用 `GET /users/me` 核对当前账号。

普通业务接口返回 `code`、`message`、`data` 和 `traceId`，成功时 `code` 为字符串 `"0"`。健康检查、SSE、文件下载和 MCP 各自使用独立的响应格式。

可直接导入 [Postman 集合](../tests/postman/os-agent.postman_collection.json)。选中一个本地环境，填写 `aegisUsername` 和 `aegisPassword`，按顺序运行。登录请求会把令牌写入该环境的 `aegisToken`，请勿共享这些变量的值。

## 从会话到报告

| 步骤 | 请求 | 使用说明 |
| --- | --- | --- |
| 选择节点 | `GET /nodes` | 选择 `managed=true` 的 `local-kylin-node`，取其 `id`。其他库存行无法路由到独立执行器 |
| 检查连接 | `POST /nodes/{id}/test` | 需要 `node:test`。检查 `data.status` 是 `OK` 还是 `OFFLINE`，并核对 `latencyMs` |
| 新建会话 | `POST /agent/sessions` | 提交 `{"nodeId":1,"title":"磁盘巡检"}`，取 `data.id` |
| 发送问题 | `POST /agent/messages` | 提交 `{"sessionId":1,"content":"查看磁盘空间使用率"}`，取 `data.runId` |
| 订阅进度 | `GET /agent/runs/{id}/events` | 用任务所属账号尽快接入 SSE。三种发送模式均会等待首个订阅者，最多 30 秒。收到 `final` 事件后关闭订阅 |
| 查看任务 | `GET /agent/runs/{id}` · `GET /agent/runs/{id}/timeline` | 查询状态与时间线 |
| 获取报告 | `GET /agent/runs/{id}/report` · `GET /agent/runs/{id}/export` | 前者返回 JSON，后者下载 Markdown 文件 |

表中的 `1` 仅为示例，请用实际的节点 ID 和会话 ID 替换。任务路径里的 `{id}` 填 `runId`。发送问题时也可选 `POST /agent/messages/smart`（ReAct）或 `POST /agent/messages/multi`（多智能体协作），请求字段相同。

## 工具、审批与知识库

| 请求 | 用途 |
| --- | --- |
| `GET /tools?enabled=true` | 查询已启用工具 |
| `POST /tools/dry-run` | 提交 `{"toolName":"os.disk.usage","args":{}}`，仅做策略校验 |
| `POST /safety/policies/test` | 提交 `{"input":"查看磁盘空间使用率"}`，检查输入命中的策略 |
| `GET /approvals?runId={id}` | 查询该任务的审批单 |
| `POST /approvals/{id}/approve` · `POST /approvals/{id}/reject` | 使用审批单 ID，正文含 `comment`。批准需 `approval:approve`，驳回需 `approval:reject` |
| `GET /audit/logs` · `GET /tools/invocations` | 查看审计记录和工具调用 |
| `GET /knowledge/list` · `GET /knowledge/docs?kbId={id}` | 查询知识库和文档 |
| `POST /knowledge/docs` | 用 `multipart/form-data` 上传 `file`，可选 `title`、`kbId` |
| `GET /knowledge/docs/{id}/progress` · `GET /knowledge/search?q=nginx` | 查看处理进度，按关键词与向量检索 |

审批操作返回审批单状态。重复提交会返回已有结果和 `alreadyDecided=true`，请另查任务状态与执行证据。普通模式驳回后任务为 `BLOCKED`。ReAct 会跳过被拒绝的动作，其他诊断步骤仍可能继续。

## 旧版 Java MCP 服务

向 `POST /mcp` 发送 JSON-RPC 2.0 请求，使用 `Authorization: Bearer <token>`。可用具备 `tool:exec:read` 的用户 JWT，也可用部署方单独配置的 `MCP_ACCESS_TOKEN`。专用令牌只用于此端点，不能登录控制台或调用 V2。先调用 `initialize`，发送 `notifications/initialized` 通知，再查询工具清单。

```json
{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}
```

`tools/list` 按身份过滤已启用的工具。使用 `agent_ops` 执行账号的工具还要求 `tool:exec:change`。工具出现在清单中不代表可经 MCP 执行。`tools/call` 仅允许策略明确放行、无需审批的 `READ_ONLY` 工具。调用方应同时检查 HTTP 状态、顶层 `error` 与 `result.isError`。旧版变更操作请从工作台发起，详见[安全说明](SECURITY.md)。
