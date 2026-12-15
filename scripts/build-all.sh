#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mvn -B -ntp package
( cd frontend && pnpm install --frozen-lockfile && pnpm run build )
echo "构建完成：backend/target/backend-1.0.0.jar executor/target/executor-1.0.0.jar frontend/dist"
