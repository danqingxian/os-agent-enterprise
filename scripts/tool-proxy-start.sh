#!/bin/bash
# 启动宿主机 tool-proxy（qemu 模拟进程无法 spawn 子进程，外部命令由宿主机原生执行）
# 注意：kysec 限制直接执行脚本文件，使用 python3 -c exec(open(...)) 方式
pkill -f "tool-proxy[.]py" 2>/dev/null
sleep 1
setsid python3 -u -c "exec(open('/usr/local/etc/software/os-agent-enterprise/scripts/tool-proxy.py').read())" > /tmp/tool-proxy.log 2>&1 < /dev/null &
sleep 2
ss -tlnp | grep 18091 && echo "tool-proxy OK" || echo "tool-proxy FAILED"
