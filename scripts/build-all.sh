#!/usr/bin/env bash
set -euo pipefail
mvn -q -DskipTests package
( cd frontend && npm install && npm run build )
echo "构建完成：backend/target/backend-1.0.0.jar executor/target/executor-1.0.0.jar frontend/dist"
