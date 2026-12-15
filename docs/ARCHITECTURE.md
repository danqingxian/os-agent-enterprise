# 旧版工作台架构

本文介绍 Java 工作台及其执行器。新版的 MCP 客户端、插件、跨服务工作流与持久化审批见[智能巡检 V2](RUNTIME.md)。两套工作台共用 Spring Boot 登录，任务记录和审批流程相互独立。

旧版将对话、决策和系统操作分开处理。浏览器连接 Spring Boot 后端，后端把结构化工具调用交给独立的 Java 执行器。外部 MCP 客户端可通过 `/api/v1/mcp` 访问受限的只读工具。

```text
Vue 控制台 ── REST / SSE ──┐
                           ├── Backend ── 签名请求 ── Executor ── 本机工具
MCP 客户端 ── JSON-RPC ────┘       │                       └── actiond（按需）
                                  ├── MySQL · 任务、策略、审批与审计
                                  └── H2 · 本地向量索引
```

## 一次巡检如何执行

1. [对话工作台](../frontend/src/views/ChatWorkspace.vue)提交问题，取得 `runId` 后订阅 SSE。后端用该 ID 关联计划、工具证据、审批和报告。
2. [AgentService](../backend/src/main/java/com/osagent/backend/service/AgentService.java) 按模式分派任务。单智能体模式先生成计划，智能路由模式根据工具结果逐步决定后续动作，多智能体模式拆分子任务并行执行后再汇总。
3. 后端校验输入、工具和参数。普通模式持久化待审批计划，批准后按已保存的步骤继续。智能和多智能体模式采用 ReAct，逐项等待人工决定。只有通过校验的变更调用才会收到短时执行票据。
4. [执行器](../executor/src/main/java/com/osagent/executor/)核对签名和操作范围，返回结果。前端展示过程与证据，并提供 Markdown 报告下载。

## 组件与配置

| 组件 | 当前实现 |
| --- | --- |
| 控制台 | Vue 3、TypeScript、Element Plus 和 ECharts。开发时由 Vite 代理 `/api` |
| 控制平面 | Java 17、Spring Boot、Spring Security 和 JDBC。业务表由 [Flyway 迁移](../backend/src/main/resources/db/migration/)维护 |
| 模型与检索 | [LlmGateway](../backend/src/main/java/com/osagent/backend/agent/LlmGateway.java) 优先读取数据库里启用的聊天模型。知识库融合 MySQL 关键词匹配和 H2 向量召回，按排名合并结果 |
| 配套服务 | Redis 连接由 Spring 配置。MinIO 按需用于对象存储，OCR 需单独配置相应服务 |
| 系统部署 | [systemd 配置](../deploy/systemd/)将后端、执行器和特权动作代理分开运行，Nginx 托管前端并转发接口 |

## 运行边界

- **节点**　[旧版节点绑定](../backend/src/main/java/com/osagent/backend/service/LegacyNodeBinding.java)将 `local-kylin-node` 关联到唯一配置的 `EXECUTOR_BASE_URL`。其他库存记录标记为 `UNMANAGED`。连接测试请求执行器的签名状态接口并计时。同机 Linux 部署可采集后端所在主机的指标，远程执行器或缺少 `/proc` 时不提供这些指标。
- **模型**　缺少聊天密钥、模型调用失败或响应为空时，不会用预设诊断填补结果。显式 `mock` 仅用于部分离线路由测试。无需模型的实际巡检可使用 [V2 内置工作流](RUNTIME.md)。
- **审批**　旧版审批单的有效期为 30 分钟。ReAct 等待对象保存在 Java 进程中，服务重启后无法恢复该单步上下文。此时再批准，系统将取消该审批，不会将其当作普通计划重新执行。

[接口速查](API.md) · [安全说明](SECURITY.md) · [验收清单](ACCEPTANCE.md)
