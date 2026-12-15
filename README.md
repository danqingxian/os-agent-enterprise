# AegisOS · 智能运维 Agent

面向麒麟操作系统的智能运维平台。运维人员可以用自然语言发起巡检，查看每一步调用的工具和返回的证据，并在执行变更前核对操作对象。

例如，输入「查看磁盘空间使用率」后，可以在工作台查看分区占用和大文件清单。若接着要求清理某个文件，系统会检查具体路径和工具权限。需要审批的操作会暂停，数据库日志等受保护的目标会被拦截。

[架构说明](docs/ARCHITECTURE.md) · [接口速查](docs/API.md) · [安全说明](docs/SECURITY.md) · [部署指南](docs/DEPLOYMENT.md) · [验收清单](docs/ACCEPTANCE.md)

## 主要功能

- **对话式运维**　支持单智能体、智能路由（ReAct）和多智能体协作。工作台通过 SSE 展示计划、执行进度和工具结果。
- **系统巡检**　查询磁盘、进程、端口、日志和服务状态，支持定位文件、追踪文件占用进程。
- **审批与审计**　按工具和参数判断风险。需审批的变更绑定任务、工具及参数，执行器校验一次性票据。任务结束后可导出 Markdown 报告。
- **知识库**　支持文档解析、分块和检索，融合 MySQL 关键词匹配与 H2 向量检索。
- **MCP 接口**　外部客户端可通过 `POST /api/v1/mcp` 发现工具并发起只读调用。需要变更时从工作台发起审批。

## 目录

```text
os-agent-enterprise/
├── backend/     # Spring Boot 控制面、Agent 编排、策略与 Flyway 迁移
├── executor/    # Java 执行器、工具实现与票据校验
├── frontend/    # Vue 3、TypeScript、Element Plus 控制台
├── deploy/      # MySQL、Redis、Nginx、systemd 与特权动作代理 actiond
├── scripts/     # 本地配置、构建、启动与健康检查
├── demo/        # MCP 和权限边界演示
├── docs/        # 架构、接口、部署与验收文档
├── tests/       # Postman 集合，单元测试在各模块的 src/test 下
└── db/          # 早期 SQL 参考，首次启动由 Flyway 建表
```

## 快速启动

在 Linux 开发环境中准备 JDK 17、Maven 3.9、Node.js 22 或 24、pnpm 9、Docker Compose v2、Bash、OpenSSL 和 curl。以下命令从仓库根目录执行。

```bash
bash scripts/init-demo.sh
docker compose --env-file .env -f deploy/podman-compose.yml up -d --wait
bash scripts/build-all.sh
bash scripts/start-demo.sh
```

打开 [本地控制台](http://127.0.0.1:5173)，使用 `admin` 和根目录 `.env` 中的 `INITIAL_ADMIN_PASSWORD` 登录。初始化脚本只需执行一次，已有账号的密码不会随重启重置。

| 服务 | 本地地址 |
| --- | --- |
| 控制台 | `http://127.0.0.1:5173` |
| 后端 API | `http://127.0.0.1:19090/api/v1` |
| 执行器 | `http://127.0.0.1:8090` |

未配置模型密钥时，对话使用模拟响应。**执行器仍会访问实际运行环境**，建议在隔离的开发机上从只读巡检开始。按 `Ctrl+C` 停止前端和 Java 服务，数据服务的关闭方式见[部署指南](docs/DEPLOYMENT.md)。

## 麒麟与龙芯部署

项目面向麒麟高级服务器操作系统 V11 与 LoongArch。部署时，`ops-agent` 负责编排与审批，`agent_ro` 运行普通执行器，`agent_ops` 仅通过 `actiond` 处理获准的特权动作。

参考[最小权限部署与迁移](deploy/LEAST_PRIVILEGE.md)核对账户、服务白名单与系统权限。接入真实模型、配置对象存储或升级旧数据库前，请先阅读[配置与升级说明](docs/DEPLOYMENT.md)。
