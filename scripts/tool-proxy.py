#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
宿主机命令执行代理 (tool-proxy)
================================
背景：executor 运行在 qemu-loongarch64 用户态模拟中，模拟进程无法 spawn 子进程
（ProcessBuilder 全部报 spawn helper exit 127）。因此需要外部命令执行的工具
（nginx -t / systemctl 启停 / 通用命令模板等）由宿主机原生进程代为执行。

接口：
  POST /exec        执行工具或通用命令（命令用 QEMU 包装在 rootfs 内执行）
  GET  /whitelist   查询当前工具白名单
  POST /whitelist   添加工具到白名单（持久化）
  DELETE /whitelist 从白名单移除工具

返回：
  {"status":"SUCCESS|FAILED|NOT_ALLOWED","exitCode":0,"stdout":"...","stderr":"...","notAllowed":bool,"tool":"..."}
安全：仅监听 127.0.0.1，仅允许白名单工具。
"""
import json
import os
import subprocess
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer

QEMU = "/opt/qemu-src/build/qemu-loongarch64"
ROOTFS = "/opt/loongarch-rootfs"
NGINX = ROOTFS + "/usr/sbin/nginx"

WHITELIST_FILE = "/opt/os-agent/tool-proxy-whitelist.json"

# 内置工具（固定实现），无需动态白名单即可调用
BUILTIN_TOOLS = {"os.nginx.test_config", "os.service.restart", "os.service.status"}

_dynamic = set()


def _load_whitelist():
    global _dynamic
    try:
        with open(WHITELIST_FILE, "r", encoding="utf-8") as f:
            data = json.load(f)
        if isinstance(data, list):
            _dynamic = {str(x) for x in data}
    except Exception:
        _dynamic = set()


def _save_whitelist():
    try:
        os.makedirs(os.path.dirname(WHITELIST_FILE), exist_ok=True)
        with open(WHITELIST_FILE, "w", encoding="utf-8") as f:
            json.dump(sorted(_dynamic), f, ensure_ascii=False, indent=2)
    except Exception as e:
        sys.stderr.write("tool-proxy: save whitelist failed: %s\n" % e)


def allowed_tools():
    return BUILTIN_TOOLS | _dynamic


def run_cmd(cmd, timeout=30):
    try:
        p = subprocess.run(cmd, capture_output=True, timeout=timeout)
        return {
            "status": "SUCCESS" if p.returncode == 0 else "FAILED",
            "exitCode": p.returncode,
            "stdout": p.stdout.decode("utf-8", errors="replace")[:4000],
            "stderr": p.stderr.decode("utf-8", errors="replace")[:4000],
        }
    except subprocess.TimeoutExpired:
        return {"status": "TIMEOUT", "exitCode": 124, "stdout": "", "stderr": "timeout"}
    except Exception as e:
        return {"status": "FAILED", "exitCode": 1, "stdout": "", "stderr": str(e)}


def execute(tool, args, command=None):
    args = args or {}
    # 通用命令执行：executor 把 build() 生成的命令列表（rootfs 内路径）交给 proxy，
    # 用 QEMU 包装后在 rootfs 里执行。用于动态白名单工具（命令模板类工具）。
    # 注意：QEMU 用户态模拟下 loongarch 进程无法 spawn 子进程，含管道/多命令的 shell 组合会失败，
    # 但单一二进制直接执行（如 nginx -t）可用。
    if command:
        if not isinstance(command, list) or not command:
            return {"status": "FAILED", "exitCode": 1, "stdout": "", "stderr": "empty command"}
        # 把 guest 内绝对路径（如 /bin/sh、/usr/sbin/nginx）映射到宿主机 rootfs 绝对路径
        exe = str(command[0])
        if exe.startswith("/") and not exe.startswith(ROOTFS):
            exe = ROOTFS + exe
        full = [QEMU, "-L", ROOTFS, exe] + [str(c) for c in command[1:]]
        return run_cmd(full, timeout=int(args.get("timeout", 30)))

    if tool == "os.nginx.test_config":
        return run_cmd([QEMU, "-L", ROOTFS, NGINX, "-t"])
    if tool == "os.service.restart":
        name = str(args.get("serviceName", "nginx"))
        if name not in ("nginx",):
            return {"status": "FAILED", "exitCode": 1, "stdout": "", "stderr": "service not allowed: " + name}
        # 先 nginx -t 校验，失败则不重启
        t = run_cmd([QEMU, "-L", ROOTFS, NGINX, "-t"])
        if t["status"] != "SUCCESS":
            return {"status": "FAILED", "exitCode": 1, "stdout": "", "stderr": "nginx -t failed, abort restart: " + t["stderr"]}
        # 优雅停止：读 pid 文件 kill，再 qemu 启动
        try:
            pid = open("/run/nginx.pid").read().strip()
            subprocess.run(["kill", pid], timeout=10)
            import time
            time.sleep(1)
        except Exception as e:
            return {"status": "FAILED", "exitCode": 1, "stdout": "", "stderr": "stop failed: " + str(e)}
        try:
            with open("/run/nginx.pid", "w") as f:
                f.write("")
        except Exception:
            pass
        # 启动（detach）
        with open("/tmp/tool-proxy-nginx.log", "a") as log:
            subprocess.Popen(
                [QEMU, "-L", ROOTFS, NGINX],
                stdout=log, stderr=log, stdin=subprocess.DEVNULL,
                start_new_session=True,
            )
        import time
        time.sleep(2)
        st = run_cmd([QEMU, "-L", ROOTFS, NGINX, "-t"])
        # 验证存活
        try:
            pid2 = open("/run/nginx.pid").read().strip()
            alive = pid2.isdigit()
        except Exception:
            alive = False
        return {
            "status": "SUCCESS" if alive else "FAILED",
            "exitCode": 0 if alive else 1,
            "stdout": "nginx restarted via qemu (pid=" + (pid2 if 'pid2' in dir() else "?") + "), config " + ("ok" if st["status"] == "SUCCESS" else "bad"),
            "stderr": "" if alive else "nginx not alive after restart",
        }
    if tool == "os.service.status":
        # executor 已有纯 Java 探测；这里作为兜底：直接探测 pid 文件
        try:
            pid = open("/run/nginx.pid").read().strip()
            alive = pid.isdigit()
            if alive:
                alive = os.path.exists("/proc/" + pid)
        except Exception:
            alive = False
        return {"status": "SUCCESS", "exitCode": 0,
                "stdout": "service=nginx active=" + ("active" if alive else "inactive"),
                "stderr": ""}
    return {"status": "FAILED", "exitCode": 1, "stdout": "", "stderr": "tool not allowed"}


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path == "/whitelist":
            self._reply({"tools": sorted(allowed_tools())})
            return
        self.send_error(404)
        return

    def do_DELETE(self):
        if self.path.startswith("/whitelist"):
            try:
                tool = self.path.split("?", 1)[0].rsplit("/", 1)[-1]
            except Exception:
                tool = ""
            _dynamic.discard(tool)
            _save_whitelist()
            self._reply({"ok": True, "tools": sorted(allowed_tools())})
            return
        self.send_error(404)
        return

    def do_POST(self):
        if self.path == "/exec":
            self._handle_exec()
            return
        if self.path == "/whitelist":
            self._handle_whitelist_add()
            return
        self.send_error(404)
        return

    def _handle_exec(self):
        try:
            length = int(self.headers.get("Content-Length", 0))
            body = json.loads(self.rfile.read(length).decode("utf-8"))
            tool = str(body.get("tool", ""))
            args = body.get("args", {})
            command = body.get("command")
        except Exception as e:
            self._reply({"status": "FAILED", "exitCode": 1, "stdout": "", "stderr": "bad request: " + str(e)})
            return
        if tool not in allowed_tools():
            self._reply({"status": "NOT_ALLOWED", "exitCode": 1, "stdout": "",
                         "stderr": "tool not allowed: " + tool, "notAllowed": True, "tool": tool})
            return
        self._reply(execute(tool, args, command))

    def _handle_whitelist_add(self):
        try:
            length = int(self.headers.get("Content-Length", 0))
            body = json.loads(self.rfile.read(length).decode("utf-8"))
            tool = str(body.get("tool", ""))
        except Exception as e:
            self._reply({"ok": False, "error": "bad request: " + str(e)})
            return
        if not tool:
            self._reply({"ok": False, "error": "tool is required"})
            return
        _dynamic.add(tool)
        _save_whitelist()
        self._reply({"ok": True, "tool": tool, "tools": sorted(allowed_tools())})

    def _reply(self, data):
        body = json.dumps(data).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, fmt, *args):
        sys.stderr.write("tool-proxy: " + fmt % args + "\n")


if __name__ == "__main__":
    port = 18091
    _load_whitelist()
    print("tool-proxy listening on 127.0.0.1:%d (whitelist=%s)" % (port, sorted(allowed_tools())), flush=True)
    HTTPServer(("127.0.0.1", port), Handler).serve_forever()
