#!/bin/bash
exec /opt/qemu-src/build/qemu-loongarch64 -L /opt/loongarch-rootfs /opt/loongarch-rootfs/usr/sbin/nginx -t "$@"
