#!/usr/bin/env bash
set -euo pipefail
mkdir -p logs
java -jar executor/target/executor-1.0.0.jar > logs/executor.log 2>&1 & echo $! > logs/executor.pid
java -jar backend/target/backend-1.0.0.jar > logs/backend.log 2>&1 & echo $! > logs/backend.pid
( cd frontend && npm run dev )
