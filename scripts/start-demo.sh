#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
v2=false
case "${1:-}" in
  "") ;;
  --v2) v2=true ;;
  *) echo "用法：bash scripts/start-demo.sh [--v2]" >&2; exit 2 ;;
esac
(( $# <= 1 )) || { echo "用法：bash scripts/start-demo.sh [--v2]" >&2; exit 2; }

# 保留 Shell 中的运行时配置，启动 Python 前才导出，避免泄漏给 uv、Java 或 Vite。
for key in "${!AEGIS_@}" AGENT_RUNTIME_TOKEN; do export -n "$key"; done
[[ -f .env ]] || { echo "请先运行 bash scripts/init-demo.sh 并启动 MySQL、Redis" >&2; exit 1; }
for jar in backend/target/backend-1.0.0.jar executor/target/executor-1.0.0.jar; do
  [[ -f "$jar" ]] || { echo "请先运行 bash scripts/build-all.sh" >&2; exit 1; }
done
if $v2; then
  command -v uv >/dev/null || { echo "启用 v2 需要 uv" >&2; exit 1; }
  runtime_token=$(source .env; printf '%s' "${AGENT_RUNTIME_TOKEN:-}")
  if [[ -z $runtime_token ]]; then
    runtime_token=$(openssl rand -hex 32)
    echo "旧版 .env 缺少 AGENT_RUNTIME_TOKEN，本次启动使用临时随机令牌。" >&2
  fi
  [[ ${#runtime_token} -ge 32 && $runtime_token != *[[:space:]]* ]] || {
    echo "AGENT_RUNTIME_TOKEN 需要至少 32 个非空白字符" >&2; exit 1;
  }
  extra=()
  if [[ -n ${AEGIS_MCP_MYSQL_HOST:-} ]] ||
     { [[ -f .env.runtime ]] && grep -q '^AEGIS_MCP_MYSQL_HOST=.' .env.runtime; }; then
    extra=(--extra monitoring)
  fi
  (cd agent-runtime && uv sync --frozen --no-dev "${extra[@]}")
fi

mkdir -p logs data/executor
pids=()
stop_services() {
  trap - EXIT INT TERM HUP
  (( ${#pids[@]} )) || return 0
  kill -TERM "${pids[@]}" 2>/dev/null || true
  for ((i=0; i<100; i++)); do
    kill -0 "${pids[@]}" 2>/dev/null || break
    sleep 0.1
  done
  kill -KILL "${pids[@]}" 2>/dev/null || true
  wait "${pids[@]}" 2>/dev/null || true
}
trap stop_services EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP

if $v2; then
  (
    # 本文件采用逐行 KEY=value，值按原文读取，不执行任何 shell 逻辑。
    if [[ -f .env.runtime ]]; then
      while IFS= read -r line || [[ -n $line ]]; do
        line=${line%$'\r'}
        [[ $line =~ ^[[:space:]]*(#|$) ]] && continue
        [[ $line =~ ^AEGIS_[A-Z0-9_]+= ]] || { echo ".env.runtime 仅允许 AEGIS_* 配置" >&2; exit 1; }
        export "$line"
      done < .env.runtime
    fi
    for key in "${!AEGIS_@}"; do export "$key"; done
    export AGENT_RUNTIME_TOKEN="$runtime_token" WEB_CONCURRENCY=1 UVICORN_WORKERS=1
    cd agent-runtime
    exec .venv/bin/python -m uvicorn aegis.api:app --host 127.0.0.1 --port 19100
  ) >logs/runtime.log 2>&1 &
  pids+=("$!")
fi

# 只向各服务传递所需配置，前端不加载仓库根目录的密钥。
(
  source .env
  : "${EXECUTOR_SHARED_SECRET:?未配置共享密钥}"
  export EXECUTOR_SHARED_SECRET
  export EXECUTOR_WORKDIR="$PWD/data/executor"
  exec java -jar executor/target/executor-1.0.0.jar
) >logs/executor.log 2>&1 &
pids+=("$!")
(
  set -a
  source .env
  for key in "${!AEGIS_@}"; do export -n "$key"; done
  if $v2; then
    export AGENT_RUNTIME_TOKEN="$runtime_token" AGENT_RUNTIME_URL=http://127.0.0.1:19100
  fi
  : "${DB_PASSWORD:?未配置数据库口令}" "${JWT_SECRET:?未配置 JWT 密钥}"
  exec java -jar backend/target/backend-1.0.0.jar
) >logs/backend.log 2>&1 &
pids+=("$!")
runtime_ready() {
  if $v2; then
    curl -fsS --max-time 3 http://127.0.0.1:19100/health | grep -Eq '"status" *: *"UP"'
  fi
}
for ((i=0; i<120; i++)); do
  for pid in "${pids[@]}"; do
    if ! kill -0 "$pid" 2>/dev/null; then
      echo "服务启动失败，请查看 logs 目录下对应服务的日志。" >&2
      exit 1
    fi
  done
  if bash scripts/smoke-test.sh >/dev/null 2>&1 && runtime_ready >/dev/null 2>&1; then
    # 直接跟踪 Vite 进程，任一服务退出时回收其他子进程。
    (cd frontend && exec node node_modules/vite/bin/vite.js --host 127.0.0.1 --port 5173 --strictPort) &
    frontend_pid=$!
    pids+=("$frontend_pid")
    status=0
    wait -n "${pids[@]}" || status=$?
    if kill -0 "$frontend_pid" 2>/dev/null; then
      echo "服务意外退出，请查看 logs 目录下对应服务的日志。" >&2
      exit 1
    fi
    exit "$status"
  fi
  sleep 1
done
echo "服务未就绪，请查看 logs 目录下对应服务的日志。" >&2
exit 1
