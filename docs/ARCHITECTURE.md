# 架构说明

AegisOS 将对话、决策和系统操作分开处理。浏览器连接 Spring Boot 后端，后端把结构化工具调用交给独立的 Java 执行器。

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
3. 后端校验输入、工具和参数。需要审批的变更暂停等待决定，批准后再签发执行票据。MCP 客户端可以发现工具和发起只读调用，变更需走工作台流程。
4. [执行器](../executor/src/main/java/com/osagent/executor/)核对签名和操作范围，返回结果。前端展示过程与证据，并提供 Markdown 报告下载。

## 组件与配置

| 组件 | 当前实现 |
| --- | --- |
| 控制台 | Vue 3、TypeScript、Element Plus 和 ECharts。开发时由 Vite 代理 `/api` |
| 控制平面 | Java 17、Spring Boot、Spring Security 和 JDBC。业务表由 [Flyway 迁移](../backend/src/main/resources/db/migration/)维护 |
| 模型与检索 | [LlmGateway](../backend/src/main/java/com/osagent/backend/agent/LlmGateway.java) 优先读取数据库里启用的聊天模型。知识库融合 MySQL 关键词匹配和 H2 向量召回，按排名合并结果 |
| 配套服务 | Redis 连接由 Spring 配置。MinIO 按需用于对象存储，OCR 需单独配置相应服务 |
| 系统部署 | [systemd 配置](../deploy/systemd/)将后端、执行器和特权动作代理分开运行，Nginx 托管前端并转发接口 |

使用开发示例配置启动空库时，聊天模型和嵌入均可在模拟模式下运行。模拟结果适合检查交互流程，真实模型的规划质量和知识检索效果需另行验证。节点列表用于记录与选择节点，当前 [ExecutorClient](../backend/src/main/java/com/osagent/backend/service/ExecutorClient.java) 使用配置指定的执行器地址。

[接口速查](API.md) · [安全说明](SECURITY.md) · [验收清单](ACCEPTANCE.md)
