# AegisOS · MCP 服务

运行时默认通过 stdio 启动本机巡检和快照服务。三个脚本都可作为独立进程运行，使用 `agent-runtime` 的 Python 3.11+ 虚拟环境与依赖锁。

| 服务 | 工具 | 访问范围 |
| --- | --- | --- |
| [linux_server.py](linux_server.py) | `disk_usage`、`find_large_files`、`process_list`、`memory_usage`、`service_status` | 本机只读，可选 Streamable HTTP |
| [reports_server.py](reports_server.py) | `save_snapshot` | 仅 stdio，由运行时在审批通过后调用 |
| [monitoring_server.py](monitoring_server.py) | `nginx_status`、`prometheus_targets`、`docker_info`、`mysql_status` | 仅 stdio，按环境变量逐项启用 |

## 本机巡检

`AEGIS_ALLOWED_ROOTS` 指定允许扫描的绝对目录，多个目录在 Linux 上以 `:` 分隔，在 Windows 上以 `;` 分隔。独立启动时必须配置。运行时内置配置默认只检查自己的 `data/inspection`，要检查实际业务目录，需在部署时明确授权。

- `disk_usage(path)` 返回目录所在分区的挂载点、容量和使用率。`path` 留空时使用第一个授权目录。
- `find_large_files(path, limit, min_bytes)` 按大小降序返回路径和字节数，仅读取元数据。默认返回 10 条，最多 100 条。每次最多检查 20,000 个目录项，下探 12 层子目录，扫描预算 5 秒。若 `truncated` 为真，结果只代表已扫描部分。`skipped` 记录无权访问、链接或跨文件系统等跳过项。
- `process_list(limit)` 返回常驻内存占用最高的进程，默认 10 条，最多 100 条。仅含 PID、名称和内存大小。`memory_usage()` 返回物理内存统计。
- `service_status(name)` 查询 Linux systemd 单元或 Windows 服务。缺少服务管理器、服务不存在或无查询权限时返回工具错误。

### 通过 HTTP 接入另一台机器

在目标机器上配置 `AEGIS_ALLOWED_ROOTS` 和随机令牌 `AEGIS_MCP_TOKEN`。以下命令均从仓库根目录运行。

```sh
uv sync --project agent-runtime --locked
uv run --project agent-runtime --locked python mcp-servers/linux_server.py --http --port 19101
```

服务只监听 `127.0.0.1:19101/mcp`，要求 Bearer 认证。跨机连接时使用可信 HTTPS 反向代理并保留 Authorization 头。运行时通过部署环境中的 `AEGIS_MCP_NODE_TOKEN` 读取同一令牌。将下方配置保存到运行时所在机器的 `agent-runtime/servers.local.json`，并让 `AEGIS_SERVERS_FILE` 指向其绝对路径。

```json
[
  {
    "id": "inspection-east",
    "name": "东区巡检",
    "nodeId": "east",
    "transport": "http",
    "url": "https://inspection.example.org/mcp",
    "tokenEnv": "AEGIS_MCP_NODE_TOKEN",
    "read": ["disk_usage", "find_large_files", "process_list", "memory_usage", "service_status"],
    "enabled": false
  }
]
```

修改部署清单后重启运行时，由有权限的管理员启用插件并刷新工具。在同一台机器上测试时，可将示例地址换成 `http://127.0.0.1:19101/mcp`。

## 可选监控

下列工具均无入参。部署人员配置目标地址和只读凭据，客户端不能传入查询、命令或目标地址。

| 工具 | 必填环境变量 | 读取内容 |
| --- | --- | --- |
| `nginx_status` | `AEGIS_MCP_NGINX_STATUS_URL` | 完整的 Nginx stub_status 地址，返回连接数、累计请求数和读写状态 |
| `prometheus_targets` | `AEGIS_MCP_PROMETHEUS_URL` | 在基地址下查询 `/api/v1/query`，只执行 `up`，返回采集目标状态及最多 100 条明细 |
| `docker_info` | `AEGIS_MCP_DOCKER_URL` | 在只读代理基地址下请求 `GET /info`，仅返回容器及镜像计数 |
| `mysql_status` | `AEGIS_MCP_MYSQL_HOST`、`AEGIS_MCP_MYSQL_USER`、`AEGIS_MCP_MYSQL_PASSWORD` | 固定的 `SHOW GLOBAL STATUS` 查询，返回运行时间、连接线程、运行线程、慢查询和中断连接计数 |

前三个数据源使用 HTTPS 或回环 HTTP，禁止重定向、URL 内嵌凭据和查询参数，响应上限 1 MiB。可将变量末尾的 `_URL` 改成 `_TOKEN` 配置各自的 Bearer 令牌。Docker 需在代理层仅放行只读请求，请勿把宿主机的 Docker socket 直接交给插件。

MySQL 需安装可选依赖 `uv sync --project agent-runtime --locked --extra monitoring`，使用专用低权限账号。可选配置 `AEGIS_MCP_MYSQL_PORT` 和 `AEGIS_MCP_MYSQL_CA`。远程连接启用 TLS 证书与主机名校验。

可把以下对象追加到部署清单的数组。替换为当前机器的脚本绝对路径，仅给每个进程传入所需的 `envKeys`。同一脚本可用不同的 `id` 和 `nodeId` 分别部署。

```json
{
  "id": "monitor-local",
  "name": "本机 Nginx 状态",
  "nodeId": "local",
  "transport": "stdio",
  "script": "/opt/aegisos/mcp-servers/monitoring_server.py",
  "envKeys": ["AEGIS_MCP_NGINX_STATUS_URL"],
  "read": ["nginx_status"],
  "enabled": false
}
```

## 快照与验证

`save_snapshot(run_id, snapshot)` 只在 `AEGIS_REPORT_DIR` 指定的受控目录中写入。文件名为 `<snapshotId>.json`，其中 `snapshotId` 是任务 ID 的 SHA-256。相同任务、相同内容的并发请求只发布一个文件，已有内容不同时拒绝覆盖。单份快照上限 1 MiB。目录应由受信账户独占并使用支持硬链接的本地文件系统。审批由运行时负责，快照进程不对外开放。

```sh
uv run --project agent-runtime --locked --extra monitoring python -m pytest mcp-servers/tests -q
```

测试启动真实 stdio 子进程和回环 HTTP 服务。Nginx、Prometheus 和 Docker 使用本地模拟响应，MySQL 使用模拟驱动连接。部署时仍需核对实际服务的权限、证书和返回格式。
