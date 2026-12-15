#!/usr/bin/env bash
set -euo pipefail
curl -fsS --max-time 3 "http://127.0.0.1:${EXECUTOR_PORT:-8090}/actuator/health" | grep -E '"status" *: *"UP"'
curl -fsS --max-time 3 "http://127.0.0.1:${BACKEND_PORT:-19090}/api/v1/actuator/health/readiness" | grep -E '"status" *: *"UP"'
echo "Executor 与 Backend 已就绪"
