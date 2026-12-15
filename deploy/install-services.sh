#!/usr/bin/env bash
# Install Backend / Executor / 特权动作代理 actiond 为受限 systemd 服务。
#   Executor  -> agent_ro   零特权（NoNewPrivileges=true、无 sudo 条目）
#   actiond   -> agent_ops  仅持有 sudoers 里逐条声明的特权动作
#   Backend   -> ops-agent  控制平面
# Build first: mvn -f executor/pom.xml clean package && mvn -f backend/pom.xml clean package
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
# shellcheck disable=SC1091
. "$HERE/deploy.conf"

die(){ echo "[install] $*" >&2; exit 1; }
log(){ echo "[install] $*"; }
[ "$(id -u)" -eq 0 ] || die "需要 root：sudo bash deploy/install-services.sh"
command -v systemctl >/dev/null 2>&1 || die "本机没有 systemd"
command -v java >/dev/null 2>&1 || die "本机没有 Java 17"

EXECUTOR_JAR="${EXECUTOR_JAR:-$ROOT/executor/target/executor-1.0.0.jar}"
BACKEND_JAR="${BACKEND_JAR:-$ROOT/backend/target/backend-1.0.0.jar}"
[ -f "$EXECUTOR_JAR" ] || die "找不到 $EXECUTOR_JAR，请先编译 Executor"
[ -f "$BACKEND_JAR" ] || die "找不到 $BACKEND_JAR，请先编译 Backend"

# 在创建系统账户、切换服务之前检查控制面配置，保留升级时已有的文件。
if [ ! -f "$CONF_DIR/backend.env" ]; then
  install -d -m 0755 -o root -g root "$CONF_DIR"
  install -m 0600 -o root -g root "$HERE/env/backend.env.example" "$CONF_DIR/backend.env"
  die "已生成 $CONF_DIR/backend.env。请配置数据库、JWT_SECRET 和首次安装口令后重新运行。"
fi
for key in DB_PASSWORD JWT_SECRET; do
  grep -Eq "^${key}=[^[:space:]]+" "$CONF_DIR/backend.env" || die "请在 $CONF_DIR/backend.env 设置 $key"
done

# Accounts/groups/sudoers are recreated from target-host facts; no appuser dependency.
bash "$HERE/setup-privileges.sh"

install -d -m 0755 -o root -g root "$CONF_DIR" "$INSTALL_PREFIX" "$AGENT_HOME_BASE"
# Executor 以 agent_ro 运行：工作目录与程序读取权限都归到只读身份
install -d -m 0750 -o "$AGENT_RO_USER" -g "$AGENT_RO_USER" \
  "$INSTALL_PREFIX/executor" "$AGENT_HOME_BASE/$AGENT_RO_USER" \
  "$AGENT_HOME_BASE/$AGENT_RO_USER/logs"
install -d -m 0750 -o "$SVC_USER" -g "$SVC_USER" \
  "$INSTALL_PREFIX/backend" /var/log/os-agent
install -d -m 0755 -o root -g root "$INSTALL_PREFIX/actiond"
# 程序文件归 root，服务账户只有读权限：Agent 改不了自己的程序
install -m 0640 -o root -g "$AGENT_RO_USER" "$EXECUTOR_JAR" \
  "$INSTALL_PREFIX/executor/executor-1.0.0.jar"
install -m 0640 -o root -g "$SVC_USER" "$BACKEND_JAR" \
  "$INSTALL_PREFIX/backend/backend-1.0.0.jar"
install -m 0755 -o root -g root "$HERE/actiond.py" "$INSTALL_PREFIX/actiond/actiond.py"
# 迁移旧部署：Executor 曾以 agent_ops 运行，工作目录里的动态白名单等状态需转交 agent_ro
if [ -d "$AGENT_HOME_BASE/$AGENT_OPS_USER" ]; then
  for f in whitelist.json; do
    [ -f "$AGENT_HOME_BASE/$AGENT_OPS_USER/$f" ] && [ ! -f "$AGENT_HOME_BASE/$AGENT_RO_USER/$f" ] && \
      install -m 0640 -o "$AGENT_RO_USER" -g "$AGENT_RO_USER" \
        "$AGENT_HOME_BASE/$AGENT_OPS_USER/$f" "$AGENT_HOME_BASE/$AGENT_RO_USER/$f" && \
      log "已迁移 $f 到 $AGENT_RO_USER 的工作目录"
  done
fi

# One randomly generated HMAC secret is shared through a root-only EnvironmentFile.
# Existing secret is preserved on upgrades so Backend and Executor remain in sync.
if [ ! -s "$CONF_DIR/shared.env" ]; then
  secret="${EXECUTOR_SHARED_SECRET:-}"
  if [ -z "$secret" ]; then
    secret="$(od -An -N32 -tx1 /dev/urandom | tr -d ' \n')"
  fi
  [ "${#secret}" -ge 32 ] || die "EXECUTOR_SHARED_SECRET 至少 32 字符"
  tmp="$(mktemp)"
  printf 'EXECUTOR_SHARED_SECRET=%s\n' "$secret" > "$tmp"
  install -m 0600 -o root -g root "$tmp" "$CONF_DIR/shared.env"
  rm -f "$tmp"
  unset secret
  log "已生成共享 HMAC 密钥（未输出明文）"
fi

# 非密钥配置每次安装都按 deploy.conf 重算（升级时才能拿到新增项）。
# 关键：EXECUTOR_ALLOWED_UNITS 与 sudoers 白名单来自同一个 ALLOW_UNITS，
# 保证"应用层以为能做的"等于"OS 层真的允许的"。
tmp="$(mktemp)"
printf '%s\n' \
  'EXECUTOR_BIND_ADDRESS=127.0.0.1' \
  'EXECUTOR_PORT=8090' \
  "EXECUTOR_WORKDIR=$AGENT_HOME_BASE/$AGENT_RO_USER" \
  'EXECUTOR_QEMU_VIEW=false' \
  "EXECUTOR_ALLOWED_UNITS=$ALLOW_UNITS" \
  "EXECUTOR_ACTIOND_URL=http://127.0.0.1:$ACTIOND_PORT" > "$tmp"
install -m 0640 -o root -g "$AGENT_RO_USER" "$tmp" "$CONF_DIR/executor.env"
rm -f "$tmp"

tmp="$(mktemp)"
printf '%s\n' \
  "ACTIOND_BIND_ADDRESS=$ACTIOND_BIND_ADDRESS" \
  "ACTIOND_PORT=$ACTIOND_PORT" \
  "ACTIOND_ALLOW_UNITS=$ALLOW_UNITS" \
  "ACTIOND_LOGPURGE=$LOGPURGE_HELPER" > "$tmp"
install -m 0640 -o root -g "$AGENT_OPS_USER" "$tmp" "$CONF_DIR/actiond.env"
rm -f "$tmp"

render_unit(){
  local src="$1" dst="$2" tmp
  tmp="$(mktemp)"
  sed \
    -e "s/^User=agent_ro$/User=$AGENT_RO_USER/" \
    -e "s/^Group=agent_ro$/Group=$AGENT_RO_USER/" \
    -e "s/^User=agent_ops$/User=$AGENT_OPS_USER/" \
    -e "s/^Group=agent_ops$/Group=$AGENT_OPS_USER/" \
    -e "s/^User=ops-agent$/User=$SVC_USER/" \
    -e "s/^Group=ops-agent$/Group=$SVC_USER/" \
    -e "s#/etc/os-agent/#$CONF_DIR/#g" \
    -e "s#/opt/os-agent/#$INSTALL_PREFIX/#g" "$src" > "$tmp"
  install -m 0644 -o root -g root "$tmp" "$dst"
  rm -f "$tmp"
}

render_unit "$HERE/systemd/os-agent-actiond.service" /etc/systemd/system/os-agent-actiond.service
render_unit "$HERE/systemd/os-agent-executor.service" /etc/systemd/system/os-agent-executor.service
render_unit "$HERE/systemd/os-agent-backend.service" /etc/systemd/system/os-agent-backend.service
systemctl daemon-reload
systemctl enable os-agent-actiond.service os-agent-executor.service os-agent-backend.service >/dev/null
systemctl restart os-agent-actiond.service
systemctl restart os-agent-executor.service
systemctl restart os-agent-backend.service

sleep 3
systemctl is-active --quiet os-agent-actiond.service || {
  journalctl -u os-agent-actiond.service -n 30 --no-pager >&2; die "actiond 启动失败"; }
systemctl is-active --quiet os-agent-executor.service || {
  journalctl -u os-agent-executor.service -n 30 --no-pager >&2; die "Executor 启动失败"; }
systemctl is-active --quiet os-agent-backend.service || {
  journalctl -u os-agent-backend.service -n 30 --no-pager >&2; die "Backend 启动失败"; }

# LoongArch 首次启动 Spring Boot 可能需要一分钟以上。systemd 的 active 只说明
# JVM 进程尚未退出，不代表 HTTP 端点已经可以接收请求，因此必须等待真实健康检查。
wait_http(){
  local name="$1" unit="$2" url="$3" deadline=$((SECONDS + 150))
  while (( SECONDS < deadline )); do
    systemctl is-active --quiet "$unit" || {
      journalctl -u "$unit" -n 50 --no-pager >&2
      die "$name 在等待就绪期间退出"
    }
    if curl -fsS --max-time 3 "$url" >/dev/null 2>&1; then
      log "$name 健康检查通过：$url"
      return 0
    fi
    sleep 2
  done
  journalctl -u "$unit" -n 50 --no-pager >&2
  die "$name 在 150 秒内未通过健康检查：$url"
}

command -v curl >/dev/null 2>&1 || die "缺少 curl，无法执行服务健康检查"
wait_http "actiond" "os-agent-actiond.service" "http://127.0.0.1:$ACTIOND_PORT/health"
wait_http "Executor" "os-agent-executor.service" "http://127.0.0.1:8090/actuator/health"
wait_http "Backend" "os-agent-backend.service" "http://127.0.0.1:19090/api/v1/actuator/health"

log "安装完成：Executor=$AGENT_RO_USER（零特权），actiond=$AGENT_OPS_USER（白名单特权），Backend=$SVC_USER"
log "运行阶段不依赖 DEPLOY_USER，也不要求 appuser/admin 拥有 NOPASSWD: ALL"
