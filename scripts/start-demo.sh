#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
[[ -f .env ]] || { echo "请先运行 bash scripts/init-demo.sh 并启动 MySQL、Redis" >&2; exit 1; }
for jar in backend/target/backend-1.0.0.jar executor/target/executor-1.0.0.jar; do
  [[ -f "$jar" ]] || { echo "请先运行 bash scripts/build-all.sh" >&2; exit 1; }
done
mkdir -p logs data/executor
# 只向各服务传递所需配置，前端不加载仓库根目录的密钥。
(
  source .env
  : "${EXECUTOR_SHARED_SECRET:?未配置共享密钥}"
  export EXECUTOR_SHARED_SECRET
  export EXECUTOR_WORKDIR="$PWD/data/executor"
  exec java -jar executor/target/executor-1.0.0.jar
) >logs/executor.log 2>&1 &
executor_pid=$!
backend_pid=
stop_services() {
  kill "$executor_pid" ${backend_pid:+"$backend_pid"} 2>/dev/null || true
  wait "$executor_pid" ${backend_pid:+"$backend_pid"} 2>/dev/null || true
}
trap stop_services EXIT
trap 'exit 130' INT TERM
(
  set -a
  source .env
  : "${DB_PASSWORD:?未配置数据库口令}" "${JWT_SECRET:?未配置 JWT 密钥}"
  exec java -jar backend/target/backend-1.0.0.jar
) >logs/backend.log 2>&1 &
backend_pid=$!
for ((i=0; i<120; i++)); do
  if ! kill -0 "$backend_pid" 2>/dev/null || ! kill -0 "$executor_pid" 2>/dev/null; then
    echo "服务启动失败，请查看 logs/backend.log 和 logs/executor.log" >&2
    exit 1
  fi
  if bash scripts/smoke-test.sh >/dev/null 2>&1; then
    cd frontend
    pnpm exec vite --host 127.0.0.1 --port 5173 --strictPort
    exit 0
  fi
  sleep 1
done
echo "服务未就绪，请查看 logs/backend.log 和 logs/executor.log" >&2
exit 1
