# 最小权限部署与迁移

## 运行身份与职责切分

三个服务跑在三个不同的受限账户上，**没有任何一个进程持有通用 sudo**：

| 服务 | 账户 | 特权 | 内核约束 |
|------|------|------|----------|
| `os-agent-executor` | `agent_ro` | **零**。没有任何 sudoers 条目 | `NoNewPrivileges=true`、`CapabilityBoundingSet=`（空）、`ProtectSystem=full` |
| `os-agent-actiond` | `agent_ops` | 仅 `/etc/sudoers.d/os-agent` 中逐条声明的动作 | `UMask=0077`、`ProtectHome=read-only` |
| `os-agent-backend` | `ops-agent` | 无 | `NoNewPrivileges=true` |

`appuser`、`admin` 等只是部署人员账户，不参与服务运行，也不是迁移前提。

### 为什么把特权动作单独拆一个进程

Executor 承载全部只读工具**和所有 LLM 输出解析**——它是攻击面最大的一半，因此权限为零，
并由内核（`NoNewPrivileges`）强制它无法通过 setuid 获得任何新特权：即使代码里出现 `sudo` 调用也会被拒。

需要提权的动作交给 `actiond`。它只接受**类型化动作**（枚举 action + 受约束参数），
从不接受命令行字符串，代码量控制在几百行，可以人工审计完：

| 动作 | 机制 | 约束 |
|------|------|------|
| `service.restart` / `service.reload` | `sudo systemctl <verb> <unit>` | 单元必须在 `ALLOW_UNITS` 内，且一律使用带 `.service` 后缀的**全名**（sudoers 逐字匹配，裸名不命中白名单） |
| `nginx.test` / `nginx.reload` | `sudo nginx -t` / `-s reload` | 固定绝对路径，由安装脚本按 `command -v` 生成 |
| `log.purge` / `log.stat` | `sudo /usr/local/libexec/os-agent-logpurge` | helper 自身再校验：仅 `/var/log` 下**已轮转、非数据库、非活跃**的日志 |

`log.purge` 是"固定程序 + 程序内部再校验"模式：**不放开 `/var/log` 写权限，也不给通用 `rm` 的 sudo**。
即使调用方被攻破，它能让 root 做的事也只有"删掉一个符合归档日志形态的文件"。

## 状态变更要通过三道门

1. **应用层**：安全网关（规则库 + LLM 复审）+ 人工审批。
2. **票据层**：审批通过签发 grant，每次调用再由 grant 派生一张 **一次性调用票据**
   `v2.runId.approvalId.exp.nonce.base64url(tool).argsHash.sig`。
   Executor 与 actiond **各自独立验签**，强制四条性质：绑定 runId、绑定工具、绑定参数指纹、nonce 用过即废。
   因此"为删除 /tmp/a.txt 签发的票据"不能用来删别的路径、不能用来重启服务、不能重放第二次。
3. **操作系统层**：`agent_ro` 完全没有 sudo；`agent_ops` 只能执行 sudoers 里那几条精确命令。
   前两层被绕过时，内核仍然拒绝。

Backend→Executor 的全部内部接口还需携带 HMAC 请求签名。Executor 只监听 `127.0.0.1:8090`，
actiond 只监听 `127.0.0.1:18092`。

### 不给运行时的能力

- **软件安装**：`os.pkg.install` 退化为"变更单"，只产出精确命令、影响面与回滚方式，由人工执行。
  理由：包管理器的 pre/post 脚本等价任意 root 代码，任何"白名单某条 yum 命令"都是假白名单。
- **端口 pid 归属**：`/proc` 解析拿不到他人进程的 pid 时如实标注 `pid=-`，不为补全一个字段去提权。
- **命令模板**：注册工具的模板禁止 shell 控制符、禁止解释器（`bash`/`python`/`awk`…）与提权器
  （`sudo`/`su`/`pkexec`…）作为首项，可执行文件必须位于系统目录——否则"注册一个工具"就成了绕过工具白名单的通道。

## MCP 协议通道

`POST /api/v1/mcp`（JSON-RPC 2.0 / Streamable HTTP）按 MCP 协议暴露同一份工具注册表。
安全上它**不是旁路**：MCP 调用不签发审批票据，因此变更类工具在此直接拒绝，
即便放行也会在 Executor 侧因缺少票据而无法写。每次调用写 `audit_logs`。

## 同架构麒麟服务器迁移

准备 Java 17、Maven、Python 3、curl、MySQL 8 和 Redis。先在项目根目录用普通账户运行 `mvn package`。主机需使用 systemd，安装脚本会修改系统账号、目录权限、sudoers 和服务配置，请先核对 [deploy.conf](deploy.conf) 中的受管目录和服务名单。

首次部署时，将 [backend.env.example](env/backend.env.example) 复制到 `/etc/os-agent/backend.env`，设为 root 所有、权限 0600。填入数据库连接、`DB_PASSWORD`、独立生成的 `JWT_SECRET` 和至少 12 个字符的 `INITIAL_ADMIN_PASSWORD`。已部署的主机请保留原配置并补齐缺项。若配置文件不存在，安装脚本会生成空白模板并退出，填好后再执行一次。

从仓库根目录安装三个服务。静态文件需另外将 `frontend/dist/` 同步到 [Nginx 配置](nginx/os-agent.conf) 指定的目录，并按实际域名配置 HTTPS。

```bash
sudo bash deploy/install-services.sh
```

脚本会在目标机上重新完成：账户与日志组、`systemctl`/`nginx` 绝对路径探测、sudoers 生成与 `visudo` 校验、
日志清理 helper 安装、随机共享密钥、三个 systemd 单元、目录与程序文件权限（程序文件归 root、服务账户只读，
Agent 改不了自己的程序）。不复制源服务器的 UID/GID，也不要求目标机存在 `appuser` 或 `NOPASSWD: ALL`。

**单一事实源**：`deploy.conf` 的 `ALLOW_UNITS` 同时生成三处——sudoers 白名单、actiond 的
`ACTIOND_ALLOW_UNITS`、Executor 的 `EXECUTOR_ALLOWED_UNITS`。应用层允许集合恒等于 OS 层允许集合，
不会再出现"应用以为能做、内核不允许"的漂移。要放开新的运维单元，改这一行再重跑安装脚本即可。

目标机若需换逻辑账户名，可以在安装时覆盖变量：

```bash
sudo AGENT_RO_USER=my_agent_ro AGENT_OPS_USER=my_agent_ops SVC_USER=my_ops_backend \
  bash deploy/install-services.sh
```

## 验收

```bash
systemctl is-active os-agent-actiond os-agent-executor os-agent-backend
systemctl show -p User,MainPID os-agent-executor os-agent-actiond os-agent-backend
# Executor 必须零特权
grep -E 'NoNewPrivs|CapEff' /proc/$(systemctl show -p MainPID --value os-agent-executor)/status
sudo -l -U agent_ro                                              # 期望：not allowed to run sudo
sudo -l -U agent_ops                                             # 期望：只有声明式白名单那几条
sudo -l -U agent_ops /usr/bin/systemctl restart nginx.service     # 期望：允许
sudo -l -U agent_ops /usr/bin/systemctl restart nginx             # 期望：拒绝（裸名不在白名单）
sudo -l -U agent_ops /usr/bin/systemctl restart sshd.service      # 期望：拒绝（未声明单元）
/usr/local/libexec/os-agent-logpurge --stat /var/log/messages     # 期望：REFUSED（活跃日志）
ss -lntp | grep -E ':8090|:18092|:19090'                          # 8090/18092 仅 127.0.0.1
curl -fsS http://127.0.0.1:18092/health
curl -fsS http://127.0.0.1:19090/api/v1/actuator/health
```

期望结果：

- Executor 用户为 `agent_ro` 且 `NoNewPrivs: 1`、`CapEff: 0000000000000000`；
- actiond 用户为 `agent_ops`，Backend 为 `ops-agent`；
- `agent_ro` 无任何 sudo；`agent_ops` 无通用 sudo，且"允许项成功、相邻越权项失败"；
- helper 拒绝活跃日志与数据库日志；
- Executor 仅监听 `127.0.0.1:8090`，actiond 仅监听 `127.0.0.1:18092`。

`deploy/setup-privileges.sh` 的自检已覆盖上述判定：它用 **Executor 真正会发出的那条命令**交给
`sudo -l` 判定，而不是 grep sudoers 文本——历史故障（裸名 `nginx` vs `nginx.service`）正是因为
grep 能过、真实调用被拒。

新增需要 root 的运维能力时，不要把 `agent_ops` 加入 wheel，也不要恢复 `NOPASSWD: ALL`。
应先把动作约束为固定程序、固定子命令、固定单元/路径，再扩展 `ALLOW_UNITS` 或新增受控 helper，
并补充"允许项成功、相邻越权项失败"的测试。
