# AegisOS 2.0 顶层设计

## 产品目标

用真实工具回答「哪台机器的哪个分区接近满载，哪些文件占用最大」，让用户能复查原始证据，在授权后保存巡检快照。用户可以接入另一台机器或独立的 MCP 插件，刷新工具清单后直接使用。遇到断连、权限不足或模型不可用时，报告明确列出未完成的检查。

保留比赛版本 main。研发分支 refactor/v2 渐进迁移。新工作台与旧工作台并存，首批迁移覆盖只读巡检、跨插件工作流、审批后保存快照。旧有 OS 维护动作继续由 Java Executor 和 actiond 管理。未经专门验证的写操作不接入新运行时。

## 组件与信任边界

```text
Vue 工作台 ── JWT ── Spring Boot /api/v1/runtime/*
                         │ 受信服务令牌 + 服务端提取的用户身份和权限
                         ▼
                FastAPI /v2/*  (127.0.0.1:19100)
                 │   LangGraph 任务、检查点、事件日志、审批
                 │   工具参数校验、节点路由、超时与预算
                 ├── MCP Client ── stdio ── 独立系统巡检服务
                 └── MCP Client ── Streamable HTTP ── 受信任远程插件
外部 MCP 客户端 ── /api/v1/mcp ── 旧版受限工具服务 ── Executor
```

- Spring Boot 保有账号、登录和权限。浏览器无法指定用户或透传任意上游地址。后端将请求转发到固定的 AGENT_RUNTIME_URL，用 AGENT_RUNTIME_TOKEN 重新鉴权，传入 X-Aegis-User（数值 ID）和 X-Aegis-Permissions（逗号分隔的权限码）。不记录令牌。新服务只在受信网络内使用。
- Python 3.11+ 运行时独立部署。单实例使用 SQLite WAL 持久化运行记录、事件、工具配置和审批，单进程调度。MySQL 仍归业务服务管理。多副本前必须引入跨实例任务认领、租约和统一存储。
- 工具身份由节点、服务、工具名和 Schema 共同确定。管理员从部署方允许的服务清单启用/停用插件和刷新发现结果，用户不能从页面提交任意程序或网络地址。插件描述和输出按不可信数据处理。工具名空间隔离，审批后复核原参数、目标和定义。外部插件不因自报只读而自动获得调用权。
- 真模型模式使用 OpenAI 兼容工具调用，按轮次、时间和 Token 预算终止。无模型时提供显式的确定性巡检工作流，直接展示真实工具结果。模型失败不得生成虚构的诊断。只记录计划、工具证据和可审计决策摘要。
- 提交时记录用户权限快照，每步核验该快照和当前插件配置。账号权限变动不会主动撤销旧任务。受控写入在审批前持久化完整步骤，批准后继续原步骤。待审批时不占用等待线程。重复审批、并发审批和过期审批不得触发二次执行。崩溃期间结果未知的写操作进入人工核查，不重放。停用工具后旧计划不得继续调用它。

## API 契约

浏览器前缀 `/api/v1/runtime`，运行时前缀 `/v2`。下列路径使用原始 JSON，不套业务层 data 包装。错误返回非 2xx 与 `{"detail":"..."}`。时间统一使用 ISO 8601 UTC 字符串。

| 路径 | 用途 |
|---|---|
| GET /catalog | 返回 {permissions:string[],modelAvailable:boolean,servers:Server[],workflows:Workflow[]} |
| POST /servers/{id}/enable、/disable、/refresh | 需要 tool:manage，返回更新后的 Server |
| POST /workflows、DELETE /workflows/{id} | 管理员注册、删除同节点只读工作流，定义包含有序的 {serverId,tool,args} 步骤 |
| GET /runs | 最近 80 条非待审任务和所有可见待审任务。可读范围为本人、授权审计人，以及处理待审任务的审批人 |
| POST /runs | {nodeId,mode:"workflow"或"agent",input,workflowId?}，返回 Run |
| GET /runs/{id} | 返回 Run，含有序 events |
| GET /runs/{id}/events?after=序号 | SSE 事件流，按序号断点续传。详情查询可作为降级路径 |
| POST /runs/{id}/cancel | 取消未终结任务 |
| POST /runs/{id}/decision | {approvalId,decision:"approve"或"reject",comment?}，需要 approval:approve |
| GET /runs/{id}/report | Markdown 证据报告 |

```text
Server   = {id,name,nodeId,transport,enabled,status,error?,tools: [{name,description,risk,inputSchema}]}
Workflow = {id,name,description,nodeId,builtin,steps:[{serverId,tool,args}]}
Run      = {id,nodeId,mode,input,status,createdAt,updatedAt,answer?,error?,events:Event[],approval?}
Event    = {seq,kind,message,at,data?}
approval = {id,tool,args,expiresAt}
```

状态包括 QUEUED、RUNNING、WAITING_APPROVAL、SUCCEEDED、FAILED、CANCELLED、REJECTED、EXPIRED、NEEDS_REVIEW。服务状态包括 ONLINE、OFFLINE、DISABLED。SSE 与任务执行生命周期独立。工作流步骤可引用上一步结构化结果，引用失败时不得臆造参数。

## 实施顺序与验收

1. 两个独立 MCP 服务与官方 Python SDK 客户端完成发现、参数校验、真实调用、故障反馈。系统巡检提供磁盘、大文件、进程、内存、服务状态五项。插件按节点配置，测试同名工具不会串节点。
2. 运行时完成无模型工作流、原生工具调用循环、工具证据、调用预算、超时和取消。输入、策略、调用与输出均能追溯到任务。
3. 保留旧执行器隔离，增加持久化审批和重启恢复，验证无批准不写入、双击不执行两次、失败不误报成功。
4. Vue 提供插件管理、巡检发起、审批、事件回看和报告导出。Java 代理进行身份转换。两套工作台清楚区分。
5. 自动化测试覆盖协议、节点、工作流、错误与权限。离线回归和真实模型评估分开记录，未运行的场景明确标记。文档提供可复现命令、配置、部署限制与回滚方式。

## 已实现的运行边界

- [运行时](agent-runtime/aegis/runtime.py)以 LangGraph 的路由、规划、执行、汇总节点推进任务。[事件存储](agent-runtime/aegis/store.py)在一次 SQLite 事务里写入任务状态、序号和事件，按状态与序号共同判断更新是否冲突。
- 进程最多并发执行 4 个任务，队列和执行中任务合计达到 64 时暂缓接收新任务。审批等待释放执行槽，15 分钟后过期。每段执行超时为 150 秒。写入前记录意图，未确认完成的写操作需要人工复核。
- 模型每次只看到目标节点允许的只读工具。单次任务最多 8 轮、16 次调用，预算为 16,000 Token。计数和证据引用检查不能代替对诊断正确性的评价。
- 用户通过[工作台](frontend/src/views/runtime/RuntimeWorkspace.vue)操作任务，浏览器刷新后按任务 ID 查询详情。SSE 为独立消费者提供按序号续传的入口。
- [运行配置与验证](docs/RUNTIME.md)列出实际启动方式和权限范围。[评测场景](agent-runtime/evals/README.md)分开记录离线检查、固定工作流和模型调用。

## 研发约定

只在项目目录内开发，不复制本地凭据、原始备份或比赛个人资料。示例不内置密钥。新增服务要有允许的工具清单、测试及断连处理。合并前检查变更、运行测试、核对依赖锁和仓库中是否含敏感配置。
