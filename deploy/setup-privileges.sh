#!/usr/bin/env bash
# =============================================================================
# os-agent 最小权限账户初始化 —— 可迁移 / 幂等 / 自探测
#
# 需求4「最小权限代理执行」的落地脚本。设计要点（保证可迁移性）：
#   · 不写死操作账户：DEPLOY_USER 自动取 $SUDO_USER / id -un（appuser、admin… 都适配）
#   · 不写死组名：只从 {systemd-journal, adm} 里挑本机真实存在的（绝不含 wheel/sudo 提权组）
#   · 不写死路径：nologin、systemctl、nginx、journalctl 一律 command -v 探测（sudoers 需绝对路径）
#   · Agent 逻辑身份固定（agent_ro/agent_ops），与"谁来部署"解耦
#   · 幂等：可反复执行，用于首装与升级
#
# 用法：  sudo bash deploy/setup-privileges.sh
# =============================================================================
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
# shellcheck disable=SC1091
. "$HERE/deploy.conf"

c_i=$'\033[36m'; c_w=$'\033[33m'; c_e=$'\033[31m'; c_0=$'\033[0m'
log(){  printf '%s[setup]%s %s\n' "$c_i" "$c_0" "$*"; }
warn(){ printf '%s[warn]%s %s\n'  "$c_w" "$c_0" "$*"; }
die(){  printf '%s[fail]%s %s\n'  "$c_e" "$c_0" "$*" >&2; exit 1; }

[ "$(id -u)" -eq 0 ] || die "需要 root：请用 sudo 运行"

# 以指定用户身份执行（runuser 优先，回退到 su）
as_user(){ local u="$1"; shift; if command -v runuser >/dev/null 2>&1; then runuser -u "$u" -- "$@"; else su -s /bin/sh "$u" -c "$(printf '%q ' "$@")"; fi; }

# ---------- 1. 探测宿主事实（不假设） ----------
detect_platform(){
  DISTRO="unknown"; [ -r /etc/os-release ] && { . /etc/os-release; DISTRO="${ID:-unknown}${VERSION_ID:+ $VERSION_ID}"; }
  ARCH="$(uname -m)"
  NOLOGIN=""; for n in /usr/sbin/nologin /sbin/nologin /bin/false; do [ -x "$n" ] && { NOLOGIN="$n"; break; }; done
  [ -n "$NOLOGIN" ] || die "找不到 nologin/false"
  # 只读日志组：仅取真实存在的（读日志用，绝不加提权组）
  LOG_GROUPS=""
  for g in systemd-journal adm; do getent group "$g" >/dev/null 2>&1 && LOG_GROUPS="${LOG_GROUPS:+$LOG_GROUPS }$g"; done
  # 维护命令绝对路径（sudoers 强制要求绝对路径，各发行版位置不同）
  SYSTEMCTL="$(command -v systemctl || true)"
  NGINX="$(command -v nginx || true)"
  JOURNALCTL="$(command -v journalctl || true)"
  # sudoers.d 是否被主配置包含
  if ! grep -qE '^[[:space:]]*[#@]includedir[[:space:]]+/etc/sudoers.d' /etc/sudoers 2>/dev/null; then
    warn "/etc/sudoers 未 includedir /etc/sudoers.d，生成的规则可能不生效"
  fi
  log "发行版=$DISTRO 架构=$ARCH nologin=$NOLOGIN"
  log "日志组=[${LOG_GROUPS:-无}] systemctl=${SYSTEMCTL:-无} nginx=${NGINX:-无}"
}

# ---------- 2. 幂等建账户 ----------
ensure_user(){ # $1=user
  local u="$1" h="$AGENT_HOME_BASE/$1"
  if id "$u" >/dev/null 2>&1; then log "账户已存在：$u"; else
    useradd -r -M -d "$h" -s "$NOLOGIN" "$u"; log "已创建账户：$u（$NOLOGIN，无密码，禁登录）"
  fi
  install -d -m 0750 -o "$u" -g "$u" "$h" 2>/dev/null || true
}

# ---------- 幂等加组 ----------
add_group(){ # $1=user $2=group
  id "$1" >/dev/null 2>&1 || return 0
  getent group "$2" >/dev/null 2>&1 || return 0
  if id -nG "$1" 2>/dev/null | tr ' ' '\n' | grep -qx "$2"; then
    log "  已在组：$1 ∈ $2"
  else
    usermod -aG "$2" "$1"; log "  加组：$1 += $2"
  fi
}

# ---------- 安装归档日志清理 helper（固定程序 + 程序内部再校验） ----------
install_logpurge_helper(){
  local src="$HERE/os-agent-logpurge"
  [ -f "$src" ] || { warn "找不到 $src，跳过日志清理 helper"; return 0; }
  command -v python3 >/dev/null 2>&1 || { warn "本机无 python3，跳过日志清理 helper"; return 0; }
  install -d -m 0755 -o root -g root "$(dirname "$LOGPURGE_HELPER")"
  install -m 0755 -o root -g root "$src" "$LOGPURGE_HELPER"
  log "已安装受控 helper：$LOGPURGE_HELPER（仅可删除 /var/log 下的归档日志）"
}

# ---------- 3. 从声明式白名单生成 sudoers（绝对路径 + visudo 校验 + 原子安装） ----------
render_sudoers(){
  local out; out="$(mktemp)"
  {
    echo "# Managed by os-agent setup-privileges.sh —— 请勿手改（换机器会按本机路径/单元重算）"
    echo "# 声明式来源：deploy.conf ALLOW_UNITS（应与工具注册表 executor_accounts 保持一致）"
    echo "Defaults:${AGENT_OPS_USER} !requiretty, env_reset, secure_path=\"/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\""
    if [ -n "$SYSTEMCTL" ]; then
      for u in $ALLOW_UNITS; do
        echo "${AGENT_OPS_USER} ALL=(root) NOPASSWD: ${SYSTEMCTL} restart ${u}, ${SYSTEMCTL} reload ${u}, ${SYSTEMCTL} status ${u}, ${SYSTEMCTL} is-active ${u}"
      done
    fi
    [ -n "$NGINX" ] && echo "${AGENT_OPS_USER} ALL=(root) NOPASSWD: ${NGINX} -t, ${NGINX} -s reload"
    # 归档日志清理：只授权"运行这个固定程序"，可删除范围由程序自身再次校验
    # （仅 /var/log 下已轮转、非数据库、非活跃的日志）。不给通用 rm，也不放开 /var/log 写权限。
    [ -x "$LOGPURGE_HELPER" ] && echo "${AGENT_OPS_USER} ALL=(root) NOPASSWD: ${LOGPURGE_HELPER}"
  } > "$out"
  visudo -cf "$out" >/dev/null || { echo '--- 生成内容 ---'; cat "$out"; rm -f "$out"; die "sudoers 校验失败"; }
  install -m 0440 -o root -g root "$out" /etc/sudoers.d/os-agent
  rm -f "$out"
  log "已安装 /etc/sudoers.d/os-agent（白名单单元：$ALLOW_UNITS）"
}

# ---------- 4. 受管用户目录 ACL ----------
# home 本身只授予 traverse(x)，不允许列目录；仅对 Desktop/桌面授予读写和默认 ACL。
# 这样 Agent 能定位和在审批后处理用户明确要求的桌面文件，但不能浏览 ~/.ssh 等目录。
configure_managed_user_dirs(){
  [ "$ENABLE_MANAGED_USER_DIR_ACL" = true ] || { log "用户目录 ACL 已禁用"; return 0; }
  command -v setfacl >/dev/null 2>&1 || { warn "本机无 setfacl，跳过受管用户目录授权"; return 0; }
  local home name managed count=0
  for home in /home/*; do
    [ -d "$home" ] || continue
    # 文件类动作由 Executor（agent_ro）执行，因此 ACL 授予 agent_ro；
    # agent_ops 只做特权动作代理，不需要用户目录权限，历史授权在此回收。
    setfacl -m "u:${AGENT_RO_USER}:--x" "$home"
    setfacl -x "u:${AGENT_OPS_USER}" "$home" 2>/dev/null || true
    for name in $MANAGED_USER_DIR_NAMES; do
      managed="$home/$name"
      [ -d "$managed" ] || continue
      setfacl -m "u:${AGENT_RO_USER}:rwx" "$managed"
      setfacl -m "d:u:${AGENT_RO_USER}:rwX" "$managed"
      setfacl -x "u:${AGENT_OPS_USER}" "$managed" 2>/dev/null || true
      setfacl -x "d:u:${AGENT_OPS_USER}" "$managed" 2>/dev/null || true
      count=$((count+1))
      log "  受管目录：$managed（home 仅穿过，目录可读写）"
    done
  done
  log "受管用户目录 ACL 完成：$count 个目录"
}

# ---------- 5. 自检（全部只读/无害，绝不执行破坏性命令） ----------
# 关键改造：不再用 grep 匹配 sudoers 文本，而是用 **Executor 真正会发出的那条命令**
# 交给 sudo 判定。历史故障（裸名 nginx vs nginx.service）正是因为 grep 能过、真实调用被拒。
sudo_allows(){ # $1=user, 其余=完整命令
  local u="$1"; shift
  local out; out="$(sudo -l -U "$u" "$@" 2>/dev/null)"
  [ -n "$out" ]
}
self_check(){
  log "———— 自检 ————"
  local first_unit; first_unit="$(printf '%s\n' $ALLOW_UNITS | head -1)"
  # 1) agent_ro 免 sudo 读系统日志（靠组授权，不靠 root）
  if [ -n "$JOURNALCTL" ]; then
    if as_user "$AGENT_RO_USER" "$JOURNALCTL" -n 3 --no-pager >/dev/null 2>&1; then
      log "  [1/6] OK：$AGENT_RO_USER 免 sudo 可读 journal（组授权生效）"
    else
      warn "  [1/6] FAIL：$AGENT_RO_USER 仍读不了 journal（确认 systemd-journal 组 / 是否新会话）"
    fi
  else warn "  [1/6] 跳过：本机无 journalctl"; fi
  # 2) 允许项必须真的被允许：用带 .service 后缀的单元全名
  if [ -n "$SYSTEMCTL" ] && [ -n "$first_unit" ]; then
    if sudo_allows "$AGENT_OPS_USER" "$SYSTEMCTL" restart "$first_unit"; then
      log "  [2/6] OK：$AGENT_OPS_USER 可执行 systemctl restart $first_unit"
    else
      warn "  [2/6] FAIL：白名单未命中 systemctl restart $first_unit（检查单元名是否带 .service）"
    fi
    # 3) 相邻越权项必须被拒：未声明的单元
    if sudo_allows "$AGENT_OPS_USER" "$SYSTEMCTL" restart sshd.service; then
      warn "  [3/6] FAIL：$AGENT_OPS_USER 竟可重启未声明的 sshd.service"
    else
      log "  [3/6] OK：未声明单元（sshd.service）被拒"
    fi
  else warn "  [2-3/6] 跳过：本机无 systemctl 或 ALLOW_UNITS 为空"; fi
  # 4) agent_ro（Executor 身份）不得有任何 sudo
  if as_user "$AGENT_RO_USER" sudo -n /bin/true >/dev/null 2>&1; then
    warn "  [4/6] FAIL：$AGENT_RO_USER 竟能 sudo（Executor 身份必须零特权）"
  else
    log "  [4/6] OK：$AGENT_RO_USER 无任何 sudo（Executor 零特权）"
  fi
  # 5) agent_ops 不得有通用 sudo
  if as_user "$AGENT_OPS_USER" sudo -n /bin/true >/dev/null 2>&1; then
    warn "  [5/6] FAIL：$AGENT_OPS_USER 拥有通用 sudo，最小权限被破坏"
  else
    log "  [5/6] OK：$AGENT_OPS_USER 无通用 sudo，仅可执行声明式白名单"
  fi
  # 6) 日志清理 helper：允许调用，但拒绝活跃日志与数据库日志
  if [ -x "$LOGPURGE_HELPER" ]; then
    local ok=true
    "$LOGPURGE_HELPER" --stat /var/log/messages >/dev/null 2>&1 && ok=false
    "$LOGPURGE_HELPER" --stat /var/log/mysqld-20260101 >/dev/null 2>&1 && ok=false
    if [ "$ok" = true ]; then
      log "  [6/6] OK：helper 拒绝活跃日志与数据库日志（仅归档日志可清理）"
    else
      warn "  [6/6] FAIL：helper 未拒绝活跃/数据库日志，请检查 $LOGPURGE_HELPER"
    fi
  else warn "  [6/6] 跳过：未安装 $LOGPURGE_HELPER"; fi
}

main(){
  log "===== os-agent 最小权限初始化 开始 ====="
  detect_platform
  log "建账户（固定逻辑身份，与操作账户 '$DEPLOY_USER' 无关）"
  ensure_user "$AGENT_RO_USER"
  ensure_user "$AGENT_OPS_USER"
  ensure_user "$SVC_USER"
  log "为 Executor 运行身份（$AGENT_RO_USER）添加日志读取组（不含 wheel/sudo）"
  for g in $LOG_GROUPS; do add_group "$AGENT_RO_USER" "$g"; done
  # dev 模式：把操作账户也补进日志组，方便本机开发直接跑
  local dev="$DEV_MODE"
  [ "$dev" = auto ] && { [ "$(id -u "$DEPLOY_USER" 2>/dev/null || echo 0)" -ge 1000 ] && dev=true || dev=false; }
  if [ "$dev" = true ]; then
    log "dev 模式：为操作账户 '$DEPLOY_USER' 补日志组"
    for g in $LOG_GROUPS; do add_group "$DEPLOY_USER" "$g"; done
  fi
  install_logpurge_helper
  render_sudoers
  configure_managed_user_dirs
  self_check
  log "===== 完成 ====="
  log "提示：改组后，已在运行的老进程需重启才会拿到新组（executor/backend）。"
}
main "$@"
