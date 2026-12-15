# 架构设计图严格对齐说明

> **历史资料** · 早期架构图与技术选型草案。Java 工作台当前实现见[旧版架构](ARCHITECTURE.md)和[安全说明](SECURITY.md)，新版编排与插件接入见[智能巡检 V2](RUNTIME.md)。

本项目按需求文档的 B/S 分层架构与多智能体状态图进行实现和目录划分。

## 分层架构映射

| 架构图组件 | 项目目录 / 模块 | 说明 |
|---|---|---|
| Browser / Vue 3 + TypeScript + Element Plus | `frontend/` | 对话、节点总览、任务与会话、审批、审计、知识库、工具策略、系统管理。 |
| Nginx | `deploy/nginx/os-agent.conf` | 静态资源托管、反向代理、SSE 转发、请求限制。 |
| Spring Boot Backend | `backend/` | 认证、RBAC、Agent API、审计、节点、审批、工具、策略、知识库、配置。 |
| 模型网关 | `backend/.../agent/LlmGateway.java` | 旧版通过 WebClient 调用聊天模型，不依赖 LangChain4j。 |
| 任务编排 | `backend/.../service/AgentService.java`、`backend/.../agent/ReactExecutor.java` | 旧版 Java 分派三种模式。V2 的 Python LangGraph 编排独立运行。 |
| Safety Gateway | `backend/.../service/SafetyGatewayService.java` | 输入、计划、工具参数、路径、风险等级、审批策略二次校验。 |
| Tool Registry | `backend/.../service/ToolRegistryService.java`、`backend/.../init/DataInitializer.java` | 工具元数据、风险等级、执行账户、审批要求。旧版 Java 服务向外提供受限的 MCP 只读接口。 |
| Audit Service | `backend/.../service/AuditService.java` | 会话、状态、工具调用、审批、安全决策、执行结果审计。 |
| Redis / DB / Vector Store | `backend/src/main/resources/application.yml`、`backend/src/main/resources/db/migration/` | Java 工作台使用 MySQL、Redis 和 H2 本地向量索引。 |
| Java OS Tool Executor | `executor/` | 使用 ProcessBuilder 参数数组和固定工具模板，禁止任意 shell 拼接。 |
| Kylin V11 + LoongArch 部署 | `deploy/kylin/`、`deploy/systemd/`、`deploy/sudoers/` | systemd、sudoers、最小权限账户、初始化脚本。 |

## Agent 状态机把控

下列流程是早期规划图。普通模式、ReAct 与多智能体模式经过的状态不同，审批单状态和任务状态分开记录。具体行为见[接口速查](API.md)。

CREATED → INPUT_CHECKING → COLLECTING_CONTEXT → PLANNING → SAFETY_CHECKING → WAITING_APPROVAL → APPROVED → EXECUTING → VERIFYING → SUCCESS / BLOCKED / FAILED / TIMEOUT / ROLLBACK_REQUIRED。

## 安全设计把控

- LLM 只生成结构化意图、计划和参数建议。
- Executor 只接收 ToolCall JSON，不接收任意 Shell 字符串。
- 高危操作必须 dry_run、生成审批单、审批通过后签发一次性 execution_token。
- 审计记录覆盖 trace_id、step_id、policy_version、input_hash、output_hash、operator。
- 外部日志、文件、知识库检索内容统一视为不可信上下文，避免 Prompt Injection 下沉到执行层。

## 本次增强范围

1. 补齐与 UI 设计图一致的商业化页面结构和视觉细节。
2. 在 `docs/design-reference/` 中纳入架构图、状态图、ER 图和全部 UI 参考图。
3. 增加 `docs/UI_ALIGNMENT.md` 和本文件作为验收对照文档。
4. 保持原后端、Executor、部署脚本、数据库脚本不破坏，前端使用同一路由与接口命名，便于继续接入真实 API 数据。
