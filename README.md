# AegisOS · 智能运维 Agent

选择一台机器，检查磁盘、内存和进程，沿着报告中的 `[E1]`、`[E2]` 回看每次工具调用的参数与结果。配置支持工具调用的模型后，还可以直接提问。

> 例如，授权目录所在分区还剩多少空间？列出目录中最大的五个文件，说明扫描有没有遗漏。

[顶层设计](agent.md) · [V2 使用指南](docs/RUNTIME.md) · [接入 MCP 服务](mcp-servers/README.md) · [场景评测](agent-runtime/evals/README.md)

## 智能巡检 V2

| 能力 | 可以做什么 |
| --- | --- |
| 工作流 | 无需模型即可巡检磁盘、内存和进程。自定义步骤可以引用之前的返回字段 |
| 智能体 | 从所选节点发现可用工具，由模型选择只读调用，回答附证据编号 |
| 插件目录 | 启停和刷新 MCP 服务，支持 stdio 和 Streamable HTTP。可选接入 Nginx、Prometheus、Docker 和 MySQL |
| 审批与恢复 | 查看待保存的快照，批准或驳回。重启后保留待审批任务，写入结果不明时转人工核查 |
| 执行记录 | 查看原始证据、部分失败和审批经过，导出 Markdown 报告 |

## 快速启动

### Windows 本机工作台

准备 Docker Desktop、JDK 17 或 21、Node.js、pnpm 和 uv，设置 `JAVA_HOME`。首次构建需要 Maven。已有后端 JAR 和前端依赖时，直接执行最后一条命令。

```powershell
mvn -pl backend package
pnpm --dir frontend install --frozen-lockfile
uv run --project agent-runtime --locked --extra monitoring python scripts/start-v2.py
```

打开[智能巡检 V2](http://127.0.0.1:5173/runtime)。账号为 `admin`，首次密码在 `data/v2/desktop.env` 的 `INITIAL_ADMIN_PASSWORD`。本机模式使用独立数据目录和数据库卷，按 `Ctrl+C` 停止。此模式不启动旧版 Linux 维护执行器，Windows 上的 systemd 服务状态查询不可用。

### Linux 完整环境

Linux 开发环境需要 JDK 17、Maven 3.9、Node.js 22 或 24、pnpm 9、Python 3.11–3.13、uv、Docker Compose v2、Bash、OpenSSL 和 curl。在仓库根目录执行以下命令。

```bash
bash scripts/init-demo.sh    # 已有 .env 时跳过
docker compose --env-file .env -f deploy/podman-compose.yml up -d --wait
bash scripts/build-all.sh
bash scripts/start-demo.sh --v2
```

用 `admin` 和初次初始化时的 `INITIAL_ADMIN_PASSWORD` 登录[本地控制台](http://127.0.0.1:5173)，打开**智能巡检 V2 → 磁盘与大文件 → 开始巡检**。默认扫描 `agent-runtime/data/inspection`，空目录也能查到所在分区的实际容量。指定业务目录或启用模型请看[运行配置](docs/RUNTIME.md#运行配置)。

`Ctrl+C` 停止本地服务。[部署指南](docs/DEPLOYMENT.md)包含数据服务的关闭和升级步骤。省略 `--v2` 可单独运行原有 Java 应用和控制台。

## 项目结构

```text
frontend/        Vue 工作台、审批、证据与报告
backend/         Spring Boot 账号、权限、V2 代理与原有 Agent
agent-runtime/   FastAPI、LangGraph、MCP 客户端、检查点与评测
mcp-servers/     系统巡检、快照、可选监控插件
executor/        Java 执行器与票据校验
deploy/          数据服务、Nginx、systemd 和 actiond
scripts/         构建、启动与端到端验证
```

## 原有工作台与部署

`/chat` 保留原有对话、知识库和系统维护流程。`/api/v1/mcp` 提供旧版只读接口。V2 使用独立的 MCP 客户端和服务，写入范围仅限审批后的巡检快照。系统维护动作仍由原有 Java 执行器管理。

项目面向麒麟高级服务器操作系统 V11 与 LoongArch。V2 当前采用单进程和本地 SQLite，目标平台部署前需验证 Python 依赖、系统服务和目录权限。

[原有架构](docs/ARCHITECTURE.md) · [接口速查](docs/API.md) · [安全说明](docs/SECURITY.md) · [最小权限部署](deploy/LEAST_PRIVILEGE.md) · [验收清单](docs/ACCEPTANCE.md)
