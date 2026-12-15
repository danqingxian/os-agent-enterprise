# API 速查

本地后端默认地址为 `http://127.0.0.1:19090/api/v1`。下表省略此前缀，完整路由见 [控制器目录](../backend/src/main/java/com/osagent/backend/controller/)。

## 登录与自检

1. 访问 `GET /actuator/health`，检查返回的 `status`。
2. 向 `POST /auth/login` 提交 JSON 字段 `username` 和 `password`。空库首次启动时，`admin` 的密码由 `INITIAL_ADMIN_PASSWORD` 设置。
3. 从响应中取出 `data.token`，后续请求携带 `Authorization: Bearer <JWT>`。用 `GET /users/me` 核对当前账号。

普通业务接口返回 `code`、`message`、`data` 和 `traceId`，成功时 `code` 为字符串 `"0"`。健康检查、SSE、文件下载和 MCP 各自使用独立的响应格式。

可直接导入 [Postman 集合](../tests/postman/os-agent.postman_collection.json)。选中一个本地环境，填写 `aegisUsername` 和 `aegisPassword`，按顺序运行。登录请求会把令牌写入该环境的 `aegisToken`，请勿共享这些变量的值。

## 从会话到报告

| 步骤 | 请求 | 使用说明 |
| --- | --- | --- |
| 选择节点 | `GET /nodes` | 取目标节点的 `id` |
| 新建会话 | `POST /agent/sessions` | 提交 `{"nodeId":1,"title":"磁盘巡检"}`，取 `data.id` |
| 发送问题 | `POST /agent/messages` | 提交 `{"sessionId":1,"content":"查看磁盘空间使用率"}`，取 `data.runId` |
| 订阅进度 | `GET /agent/runs/{id}/events` | 尽快接入 SSE，普通模式会等待首个订阅者，最多 30 秒。收到 `final` 事件后关闭订阅 |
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
| `POST /approvals/{id}/approve` · `POST /approvals/{id}/reject` | 使用审批单 ID，正文含 `comment`。批准后可能立即执行变更 |
| `GET /audit/logs` · `GET /tools/invocations` | 查看审计记录和工具调用 |
| `GET /knowledge/list` · `GET /knowledge/docs?kbId={id}` | 查询知识库和文档 |
| `POST /knowledge/docs` | 用 `multipart/form-data` 上传 `file`，可选 `title`、`kbId` |
| `GET /knowledge/docs/{id}/progress` · `GET /knowledge/search?q=nginx` | 查看处理进度，按关键词与向量检索 |

## MCP

使用同一 JWT，向 `POST /mcp` 发送 JSON-RPC 2.0 请求。先调用 `initialize`，发送 `notifications/initialized` 通知，再查询工具清单。

```json
{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}
```

`tools/list` 会列出已启用的工具。`tools/call` 拒绝变更类和需要审批的工具，调用方应同时检查顶层 `error` 与 `result.isError`。需要变更时请从工作台发起，详见[安全说明](SECURITY.md)。
