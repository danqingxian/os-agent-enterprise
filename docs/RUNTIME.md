# 智能巡检 V2 使用指南

先按[快速启动](../README.md#快速启动)启动服务。控制台访问 `/api/v1/runtime`，Spring Boot 核对 JWT 后转发到 `127.0.0.1:19100/v2`。运行时用官方 Python MCP SDK 建立会话、发现工具和调用插件。旧版 `/api/v1/mcp` 和 V2 的任务接口彼此独立。

Windows 本机启动器使用 `data/v2/runtime` 存放 SQLite 和快照，默认扫描 `data/v2/runtime/inspection`。它从仓库根目录读取可选的 `.env.runtime`，独立生成并保留 `data/v2/desktop.env`，正常关闭时保留数据库卷。追加 `--check` 可用临时数据库完成登录和 MCP 就绪检查后自动退出。下面的目录示例按 Linux 完整环境书写。

## 第一次巡检

1. 登录后进入 **智能巡检 V2**，选择节点 `local` 和工作流“磁盘与大文件”。可在 `agent-runtime/data/inspection` 中放一个测试文件，方便核对结果。
2. 点击“开始巡检”。第一条证据显示授权目录所在分区的容量，第二条列出该目录下最大的文件。跳过数量和截断标记决定了结论的适用范围。
3. 选择“审批保存巡检快照”。先检查磁盘和内存，再核对待写入的参数。驳回后不会写文件。批准后在 `agent-runtime/data/reports` 查看 JSON，文件名由任务 ID 的 SHA-256 生成。
4. 在最近任务中重开记录，展开工具参数与原始结果，下载 Markdown。取消任务只会终止后续步骤，已经发出的写入不可撤销。

### 自定义工作流

在“工作流”里选择节点并添加步骤，例如先调用 `linux.disk_usage`，参数填 `{}`。第二步选择 `linux.find_large_files`，参数填入以下 JSON。

```json
{"path":"$steps.0.path","limit":5,"min_bytes":1048576}
```

编号从 0 起。引用必须占据整个值，支持对象字段和数组下标。每次执行时再校验解析后的参数。无法解析时任务停止并保留已完成步骤的证据。自定义工作流最多 16 步，限同一节点的只读工具，可跨插件。新建的工作流供该部署的用户共享，删除定义不会更改已提交任务。

## 运行配置

`scripts/init-demo.sh` 为后端与运行时生成 `AGENT_RUNTIME_TOKEN`。已有旧版 `.env` 时，`--v2` 会在缺少共享令牌时生成本次启动专用值。浏览器和 MCP 子进程均无需该令牌。

可将 [runtime.env.example](../deploy/env/runtime.env.example) 复制为根目录 `.env.runtime`。逐行写入 `AEGIS_*=值`，不要加引号、`export` 或 Shell 表达式。改完后重启。

| 变量 | 作用 |
| --- | --- |
| `AEGIS_ALLOWED_ROOTS` | 允许扫描的绝对目录。Linux 使用冒号分隔，Windows 使用分号。未指定路径时使用首个授权目录 |
| `AEGIS_DATA_DIR` | SQLite、巡检样本与快照所在目录。开发环境默认 `agent-runtime/data` |
| `AEGIS_SERVERS_FILE` | 外置插件 JSON 清单的绝对路径。新增节点、HTTPS 代理和监控示例见 [MCP 服务](../mcp-servers/README.md) |
| `AEGIS_LLM_BASE_URL` | 兼容 Chat Completions 的 API 基址，通常以 `/v1` 结尾，运行时追加 `/chat/completions` |
| `AEGIS_LLM_MODEL`、`AEGIS_LLM_API_KEY` | 支持原生函数调用的模型名与服务凭据。三项完整时页面允许选择“智能体” |

模型配置独立于旧版模型表。启用后，问题、所选节点的只读工具定义和工具证据会发送给配置的模型服务，可能包含文件路径、服务名和进程名。先明确授权范围。模型只能选择已发现且显式允许的只读工具。一次任务最多 8 轮、16 次工具调用、16,000 Token 预算。请求前估算输入，优先使用服务返回的 usage 计数。无有效证据引用、模型异常、重复调用或预算超限时停止。证据编号检查只能确认引用存在，无法证明模型推断正确。

### 节点和插件

`nodeId` 决定一次任务能访问哪些服务，`serverId` 在安装清单里唯一。管理员通过部署文件声明脚本、端点和允许调用的工具，工作台可刷新、启用或停用清单内的服务。修改部署文件需要重启。刷新发现结果无需重启，刷新失败会标记离线，旧任务下次调度时重新校验目标与工具定义。

内置工作流绑定 `local`。要巡检其他节点，按[接入说明](../mcp-servers/README.md)部署远端巡检服务并配置令牌、节点标识和允许列表，然后为该节点创建工作流，或在智能体模式选中该节点。每次工具调用建立独立 MCP 会话，stdio 插件需承担进程启动时间。

### 权限与恢复

| 动作 | 必需权限或约束 |
| --- | --- |
| 提交任务 | `chat:send` 和 `tool:exec:read` |
| 提交保存快照 | 另需 `tool:exec:change` |
| 批准或驳回 | `approval:approve`。演示管理员可自审，未实施双人分离 |
| 插件启停、刷新和工作流增删 | `tool:manage` |
| 浏览和取消 | 可查看自己的任务，`audit:view` 可查看全部，审批人可查看待审批任务。只有发起者可取消 |
| 下载报告 | 对该任务可见且具备 `report:export` |

运行时在接受任务时记录权限快照，每步核验该快照以及当前插件允许列表。角色修改不会主动撤销已提交任务。每条事件和对应检查点在同一 SQLite 事务中更新。读取 `GET /api/v1/runtime/runs/{id}/events?after=N` 可从上次序号继续，连接最多持续约 24 秒。工作台通过详情轮询恢复执行记录，关闭浏览器不影响运行。

等待审批时释放执行槽，审批有效期 15 分钟。重启会恢复排队和未完成的读取任务，已完成的步骤直接使用记录里的证据。未知写入结果采用 `NEEDS_REVIEW`，按任务编号核对快照文件和内容后再决定是否另建任务。旧版对话中的 ReAct 审批仍依赖进程内上下文，无法据此恢复。

### 独立运行与回退

在已有共享令牌的环境中，可单独启动 Python 服务。下列命令只会在回环地址监听，`GET /health` 返回就绪状态。插件健康情况请看目录。

```bash
cd agent-runtime
uv sync --locked --extra monitoring
uv run --frozen --extra monitoring uvicorn aegis.api:app --host 127.0.0.1 --port 19100 --workers 1
```

部署时将 `agent-runtime` 与 `mcp-servers` 放在 `/opt/os-agent` 下，在目标架构安装服务用户可执行的 Python 3.11–3.13 并创建虚拟环境。按 [systemd 示例](../deploy/systemd/os-agent-runtime.service)设置 `/etc/os-agent/runtime-token.env`，后端与运行时使用同一份令牌文件。可选 `/etc/os-agent/runtime.env` 仅由运行时读取。服务数据保存在 `/var/lib/os-agent-runtime`。原安装脚本不会自动启用新服务。

每个数据目录只允许运行一个 worker。缺少分布式任务认领、跨实例锁及数据保留策略，部署方需安排容量监控和备份。回退时停止运行时并移除启动参数 `--v2`，原有应用可独立使用。保留整个运行时数据目录以便恢复，停止服务后再备份 SQLite 和快照。

## 验证

从仓库根目录运行。完整验证需要本地 `mysql:8.0`、`redis:7-alpine` 镜像和已构建的后端 JAR。端到端脚本使用随机本地端口、独立 Compose 项目和临时账号。Windows 需将 `JAVA_HOME` 指向实际 JDK 路径。

```bash
cd agent-runtime
uv sync --locked --extra monitoring
uv run --frozen --extra monitoring pytest -q tests ../mcp-servers/tests evals
uv run --frozen --extra monitoring python evals/evaluate.py
uv run --frozen --extra monitoring python ../scripts/verify-v2.py
```

设置 `VERIFY_V2_UI=1` 可附加浏览器实测。需已构建 `frontend/dist`，Node 可解析 Playwright，`CHROME_PATH` 可指定本机 Chrome。脚本登录后发起一次实际巡检，并在 `logs/verified-runtime.png` 留下截图。模型评测需另行显式运行，详见[场景集说明](../agent-runtime/evals/README.md)。
