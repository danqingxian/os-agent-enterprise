#!/bin/bash
# executor 一键重启：重新打包 + 重启系统服务
# 用法：改完 executor 源码后执行本脚本即可，无需手动分两步
set -e
cd "$(dirname "$0")/../executor"

echo "==> [1/3] 重新打包 executor..."
mvn -q package -DskipTests

echo "==> [2/3] 重启系统服务 os-agent-executor..."
systemctl restart os-agent-executor
sleep 3

echo "==> [3/3] 验证状态..."
if systemctl is-active os-agent-executor >/dev/null 2>&1; then
  echo "OK: 服务 active"
else
  echo "FAILED: 服务未运行，查看日志: journalctl -u os-agent-executor -n 50"
  exit 1
fi
ss -lntp 2>/dev/null | grep 8090 || echo "WARN: 8090 未监听，请检查日志"
