#!/usr/bin/env bash
# 仅生成本地演示配置，不覆盖已有凭据。
set -euo pipefail
cd "$(dirname "$0")/.."
command -v openssl >/dev/null || { echo "需要 openssl 生成本地密钥" >&2; exit 1; }
umask 077
set -C
db_password=$(openssl rand -hex 24)
jwt_secret=$(openssl rand -hex 32)
shared_secret=$(openssl rand -hex 32)
runtime_token=$(openssl rand -hex 32)
admin_password=$(openssl rand -hex 12)
cat > .env <<EOF
DB_PORT=13306
REDIS_PORT=16379
DB_PASSWORD=$db_password
JWT_SECRET=$jwt_secret
EXECUTOR_SHARED_SECRET=$shared_secret
AGENT_RUNTIME_TOKEN=$runtime_token
INITIAL_ADMIN_PASSWORD=$admin_password
EOF
echo "本地配置已写入 .env，首次登录使用 admin 和文件中的 INITIAL_ADMIN_PASSWORD。"
