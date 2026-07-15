#!/usr/bin/env bash
set -euo pipefail
id ops-agent >/dev/null 2>&1 || useradd -r -m -d /var/lib/os-agent -s /sbin/nologin ops-agent
id agent_ro >/dev/null 2>&1 || useradd -r -m -d /var/lib/os-agent -s /sbin/nologin agent_ro
id agent_ops >/dev/null 2>&1 || useradd -r -m -d /var/lib/os-agent -s /sbin/nologin agent_ops
install -d -o ops-agent -g ops-agent /opt/os-agent /etc/os-agent /var/log/os-agent /var/lib/os-agent
install -m 0440 deploy/sudoers/os-agent /etc/sudoers.d/os-agent
visudo -cf /etc/sudoers.d/os-agent
cp deploy/env/backend.env.example /etc/os-agent/backend.env
cp deploy/env/executor.env.example /etc/os-agent/executor.env
cp deploy/systemd/os-agent-backend.service /etc/systemd/system/
cp deploy/systemd/os-agent-executor.service /etc/systemd/system/
systemctl daemon-reload
echo "初始化完成：请编辑 /etc/os-agent/*.env 后启动服务。"
