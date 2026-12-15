# 旧版工作台部署与升级

本文覆盖 Spring Boot、Java Executor 与旧版控制台。`bash scripts/start-demo.sh` 启动这套服务。需要同时使用智能巡检 V2 时，加上 `--v2`，并按 [V2 使用指南](RUNTIME.md) 安装 Python 运行环境、配置 MCP 服务与可选模型。

## 本地开发

[快速启动](../README.md#快速启动)使用 Docker Compose 提供 MySQL 8 和 Redis 7。两个 Java 服务和 Vite 在宿主机运行。可在 Windows 上构建和运行单元测试，验证依赖 Linux 文件系统和系统工具的执行路径时请使用隔离的 Linux 环境。

| 配置 | 本地默认值或用途 |
| --- | --- |
| `DB_PORT` / `REDIS_PORT` | 初始化脚本在 `.env` 中写入 `13306` 和 `16379`，仅绑定本机。未用脚本时应用默认连接 `3306` 和 `6379` |
| `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` | 外部 MySQL 的 JDBC 地址、账号和口令。完整 URL 优先于端口配置。默认库名和用户名均为 `osagent` |
| `REDIS_HOST` / `REDIS_PASSWORD` | 外部 Redis 地址和可选口令 |
| `JWT_SECRET` / `EXECUTOR_SHARED_SECRET` | 分别用于登录令牌和服务间签名。独立生成，后者需在后端、执行器与启用的 actiond 之间保持一致 |
| `INITIAL_ADMIN_PASSWORD` | 仅在用户表为空时初始化 `admin`，至少 12 个字符，最多 72 字节。登录并妥善保存口令后可从部署配置中移除 |
| `EXECUTOR_BASE_URL` | 旧版唯一执行器地址，默认 `http://127.0.0.1:8090`。后端仅在回环地址且 Linux 指标源可读时提供本机指标 |
| `MCP_ACCESS_TOKEN` | 可选的 Java MCP 专用只读令牌。与 JWT 签名密钥、`AGENT_RUNTIME_TOKEN` 分开生成和保管 |

`scripts/start-demo.sh` 会读取根目录 `.env`，仅使用自己生成或检查过的 Bash 配置。直接运行 JAR 时请向进程提供环境变量。开发配置与服务器的 systemd 环境文件分开维护，切勿提交真实凭据。

在另一终端检查服务。等后端就绪检查返回 `"status":"UP"` 后再登录。启动失败时查看 `logs/backend.log` 和 `logs/executor.log`。启用 V2 时另查 `logs/runtime.log` 和运行时的 `GET /health`。

```bash
curl -fsS http://127.0.0.1:19090/api/v1/actuator/health/readiness
bash scripts/smoke-test.sh
```

关闭开发服务后，在项目根目录停止 MySQL 和 Redis。下面的命令保留 MySQL 数据卷，再次启动请沿用同一份 `.env`。

```bash
docker compose --env-file .env -f deploy/podman-compose.yml down
```

## 接入模型与文档服务

- **对话模型**　首次启动前配置 `LLM_PROVIDER`、`LLM_BASE_URL`、`LLM_MODEL`、`LLM_API_KEY`。模型表为空时写入默认模型，之后优先使用数据库中启用的配置。缺少密钥、请求失败或返回空内容时，不会自动生成模拟诊断。显式 `LLM_PROVIDER=mock` 仅保留部分离线路由逻辑。V2 使用独立的 `AEGIS_LLM_*` 配置。
- **向量与 OCR**　默认 `EMBEDDING_PROVIDER=mock`，适合检查流程。使用 SiliconFlow 时设置 `EMBEDDING_PROVIDER=siliconflow` 和 `SILICONFLOW_API_KEY`。视觉识别可使用同一服务，PaddleOCR 另需 `PADDLEOCR_TOKEN`。本地向量索引保存在 `data/` 下。
- **对象存储**　使用文档存储功能前配置 `MINIO_ENDPOINT`、`MINIO_ACCESS_KEY`、`MINIO_SECRET_KEY` 和 `MINIO_BUCKET`。缺少必要配置时跳过 MinIO 初始化。

## 数据库迁移

全新安装使用空的 MySQL 8 数据库，由 [Flyway 脚本](../backend/src/main/resources/db/migration/)自动迁移到 V30。不要先导入 `db/` 里的历史脚本。

从旧环境升级前，备份数据库、向量索引和配置，在副本上验证迁移及重启。

- V16 修复截断的 SQL，V17 移除了对数据库全局事件调度的修改，V18 清理了行尾空格，V27 保留用户自建的空策略。核对已有库的 `flyway_schema_history` 和实际表结构，特别留意失败记录与校验和差异。
- V22.1 补齐工具表的 `template`、`approval_policy`、`call_count`、`timeout`、`constraints`。已执行 V23 或更高版本的旧库可能跳过它。若缺列，请在备份副本上核对并执行[补列脚本](../backend/src/main/resources/db/migration/V22_1__tool_registry_columns.sql)，确认结果后再升级。
- V30 补齐指标采样、知识分块、自动诊断和任务队列结构。旧库中的账号与口令会保留，请停用不需要的演示账号并更换沿用的旧口令。

## 麒麟服务器

按[最小权限部署指南](../deploy/LEAST_PRIVILEGE.md)配置系统账户、systemd 和 Nginx，完成后按[验收清单](ACCEPTANCE.md)核对。原生 LoongArch 请保持 `EXECUTOR_QEMU_VIEW=false`。`scripts/tool-proxy*` 等脚本用于早期 QEMU 实验，常规部署无需启动。
