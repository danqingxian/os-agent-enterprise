#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
os-agent-actiond —— 特权动作代理（需求 4「最小权限代理执行」的特权侧）。

分工：
  · Executor 以 agent_ro 运行：零特权、NoNewPrivileges=true、无 sudo 条目。
    它承载全部只读工具和所有 LLM 输出解析——攻击面最大的那一半，权限为零。
  · 本程序以 agent_ops 运行：只接受**类型化动作**（枚举 action + 受约束参数），
    从不接受命令行字符串。它的全部特权来自 /etc/sudoers.d/os-agent 里逐条精确的授权。

因此"能做什么"由本文件几百行代码 + sudoers 白名单共同界定，而不是由 LLM 的输出界定。

安全约束：
  · 只监听 127.0.0.1；
  · 变更类动作必须携带 Backend 签发的一次性审批票据（v2），本程序**独立验签**，
    不信任调用方声称"已经审过了"；
  · 单元名必须在 ALLOW_UNITS 内，且一律使用带 .service 后缀的全名（sudoers 逐字匹配）；
  · 日志清理只转交给固定 helper，由 helper 再次校验归档日志形态。
"""
import base64
import hashlib
import hmac
import json
import os
import re
import subprocess
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BIND = os.environ.get("ACTIOND_BIND_ADDRESS", "127.0.0.1")
PORT = int(os.environ.get("ACTIOND_PORT", "18092"))
SECRET = os.environ.get("EXECUTOR_SHARED_SECRET", "")
ALLOW_UNITS = [u for u in re.split(r"[,;\s]+", os.environ.get("ACTIOND_ALLOW_UNITS", "")) if u]
SUDO = "/usr/bin/sudo"
SYSTEMCTL = os.environ.get("ACTIOND_SYSTEMCTL", "/usr/bin/systemctl")
NGINX = os.environ.get("ACTIOND_NGINX", "/usr/sbin/nginx")
LOGPURGE = os.environ.get("ACTIOND_LOGPURGE", "/usr/local/libexec/os-agent-logpurge")
TIMEOUT = int(os.environ.get("ACTIOND_TIMEOUT", "60"))

# 只读动作无需审批票据；变更动作必须携带有效的一次性票据
READ_ACTIONS = {"nginx.test", "log.stat"}
CHANGE_ACTIONS = {"service.restart", "service.reload", "nginx.reload", "log.purge"}
# 票据 nonce 一次性记账：{nonce: 过期时间}
_used_nonces = {}


def unit_name(raw):
    s = str(raw or "").strip()
    if not re.fullmatch(r"[A-Za-z0-9@_.:\-]+", s):
        raise ValueError("bad unit name: %r" % raw)
    return s if "." in s else s + ".service"
def canonical(value):
    if value is None:
        return "~"
    if isinstance(value, bool):
        return "true" if value else "false"
    if isinstance(value, dict):
        items = sorted((str(k), v) for k, v in value.items())
        return "{" + "".join(k + "=" + canonical(v) + ";" for k, v in items) + "}"
    if isinstance(value, list):
        return "[" + "".join(canonical(v) + ";" for v in value) + "]"
    if isinstance(value, int):
        return str(value)
    if isinstance(value, float) and value.is_integer():
        return str(int(value))
    return str(value)

def args_hash(args):
    return hashlib.sha256(canonical(args or {}).encode()).hexdigest()[:32]

def decode_tool(value):
    try:
        padding = "=" * (-len(value) % 4)
        return base64.urlsafe_b64decode(value + padding).decode()
    except Exception:
        return None

ACTION_TO_TOOL = {
    "service.restart": "os.service.restart",
    "service.reload": "os.service.reload",
    "nginx.test": "os.nginx.test_config",
    "nginx.reload": "os.nginx.reload",
    "log.purge": "os.file.delete",
    "log.stat": "os.file.info",
}


def check_token(token, action, tool_name, tool_args, params):
    """独立校验 Backend 签发的一次性票据（格式与 Java 侧 ExecutionTokenVerifier 一致）。"""
    expected_tool = ACTION_TO_TOOL.get(action)
    if not expected_tool or tool_name != expected_tool:
        return "动作与工具不匹配"
    if action in ("service.restart", "service.reload"):
        try:
            if unit_name(tool_args.get("serviceName")) != unit_name(params.get("unit")):
                return "动作参数与审批参数不匹配"
        except (ValueError, AttributeError):
            return "动作参数格式错误"
    if action in ("log.purge", "log.stat"):
        if os.path.normpath(str(tool_args.get("path") or "")) != os.path.normpath(str(params.get("path") or "")):
            return "动作路径与审批路径不匹配"
    if action in READ_ACTIONS:
        return None
    if not SECRET:
        return "actiond 未取到共享密钥，拒绝一切变更动作"
    if not token:
        return "变更动作需要审批票据"
    parts = token.split(".")
    if len(parts) != 8 or parts[0] != "v2":
        return "票据格式不支持"
    bound_tool = decode_tool(parts[5])
    if bound_tool != tool_name:
        return "票据绑定了其他工具"
    if parts[6] != args_hash(tool_args):
        return "票据绑定了其他参数"
    try:
        expires_at = int(parts[3])
    except ValueError:
        return "票据格式错误"
    now = int(time.time())
    if expires_at < now:
        return "票据已过期"
    claims = ".".join(parts[:7])
    expected = base64.urlsafe_b64encode(
        hmac.new(SECRET.encode(), claims.encode(), hashlib.sha256).digest()).decode().rstrip("=")
    if not hmac.compare_digest(expected, parts[7]):
        return "票据签名不匹配"
    nonce = parts[4]
    for k, v in list(_used_nonces.items()):
        if v < now:
            _used_nonces.pop(k, None)
    if nonce in _used_nonces:
        return "票据已被使用"
    _used_nonces[nonce] = expires_at
    return None


def run(argv):
    try:
        p = subprocess.run(argv, capture_output=True, text=True, timeout=TIMEOUT)
        status = "SUCCESS" if p.returncode == 0 else "FAILED"
        return {"status": status, "exitCode": p.returncode, "stdout": p.stdout, "stderr": p.stderr}
    except subprocess.TimeoutExpired:
        return {"status": "TIMEOUT", "exitCode": 124, "stdout": "", "stderr": "动作执行超时"}
    except Exception as e:  # noqa: BLE001
        return {"status": "FAILED", "exitCode": 1, "stdout": "", "stderr": str(e)}


def dispatch(action, params, token, tool_name, tool_args):
    if action not in READ_ACTIONS | CHANGE_ACTIONS:
        return {"status": "FAILED", "exitCode": 1, "stdout": "", "stderr": "未知动作：%s" % action}
    reject = check_token(token, action, tool_name, tool_args, params)
    if reject:
        return {"status": "BLOCKED", "exitCode": 77, "stdout": "", "stderr": reject}

    if action in ("service.restart", "service.reload"):
        try:
            unit = unit_name(params.get("unit"))
        except ValueError as e:
            return {"status": "FAILED", "exitCode": 1, "stdout": "", "stderr": str(e)}
        if unit not in ALLOW_UNITS:
            return {"status": "BLOCKED", "exitCode": 77, "stdout": "",
                    "stderr": "单元不在允许集合内：%s（允许：%s）" % (unit, " ".join(ALLOW_UNITS))}
        verb = "restart" if action == "service.restart" else "reload"
        return run([SUDO, "-n", SYSTEMCTL, verb, unit])

    if action == "nginx.test":
        return run([SUDO, "-n", NGINX, "-t"])
    if action == "nginx.reload":
        return run([SUDO, "-n", NGINX, "-s", "reload"])

    if action in ("log.purge", "log.stat"):
        path = str(params.get("path") or "")
        if not path.startswith("/var/log/") or ".." in path:
            return {"status": "BLOCKED", "exitCode": 77, "stdout": "",
                    "stderr": "只允许清理 /var/log 下的归档日志：%s" % path}
        flag = "--delete" if action == "log.purge" else "--stat"
        return run([SUDO, "-n", LOGPURGE, flag, path])

    return {"status": "FAILED", "exitCode": 1, "stdout": "", "stderr": "动作未实现：%s" % action}


class Handler(BaseHTTPRequestHandler):
    server_version = "os-agent-actiond/1.0"

    def _send(self, code, payload):
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):  # noqa: N802
        if self.path.rstrip("/") in ("/health", ""):
            self._send(200, {"status": "UP", "allowedUnits": ALLOW_UNITS,
                             "actions": sorted(READ_ACTIONS | CHANGE_ACTIONS)})
        else:
            self._send(404, {"status": "FAILED", "stderr": "not found"})

    def do_POST(self):  # noqa: N802
        if self.path.rstrip("/") != "/action":
            self._send(404, {"status": "FAILED", "stderr": "not found"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            req = json.loads(self.rfile.read(length).decode("utf-8") or "{}")
        except Exception as e:  # noqa: BLE001
            self._send(400, {"status": "FAILED", "exitCode": 1, "stdout": "", "stderr": "bad request: %s" % e})
            return
        action = str(req.get("action", ""))
        params = req.get("params") or {}
        token = req.get("executionToken") or ""
        tool_name = str(req.get("toolName", ""))
        tool_args = req.get("toolArgs") or {}
        res = dispatch(action, params if isinstance(params, dict) else {}, token,
                       tool_name, tool_args if isinstance(tool_args, dict) else {})
        sys.stderr.write("[actiond] action=%s status=%s\n" % (action, res.get("status")))
        sys.stderr.flush()
        self._send(200, res)

    def log_message(self, fmt, *args):  # 静音默认访问日志，保留自定义审计行
        return


def main():
    if os.geteuid() == 0:
        sys.exit("actiond 不应以 root 运行：它的特权只应来自 sudoers 白名单")
    srv = ThreadingHTTPServer((BIND, PORT), Handler)
    sys.stderr.write("[actiond] listening on %s:%d allowUnits=%s\n" % (BIND, PORT, " ".join(ALLOW_UNITS)))
    sys.stderr.flush()
    srv.serve_forever()


if __name__ == "__main__":
    main()
