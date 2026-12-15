#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
审批票据边界取证（演示用，全部只读/无害）。

直接调用 Executor 的内部接口（携带合法 HMAC 请求签名），逐条验证审批票据的四条性质：
  1) 换工具用     —— 为「重启服务」签发的票据，不能拿来删文件
  2) 换参数用     —— 批的是 A 路径，不能拿去删 B 路径
  3) 重放         —— 同一张票据用第二次必须被拒
  4) 过期         —— 超时票据必须被拒
外加两条 OS 侧边界：未声明的服务单元、活跃日志。

用法：python3 demo/verify-guardrails.py      （需 root 读取共享密钥）
"""
import base64
import hashlib
import hmac
import json
import subprocess
import sys
import time
import urllib.error
import urllib.request

URL = "http://127.0.0.1:8090/internal/tool/execute"
RUN_ID = 900
OK, BAD = "\033[32m✓\033[0m", "\033[31m✗\033[0m"


def secret():
    r = subprocess.run(["sudo", "sed", "-n", "s/^EXECUTOR_SHARED_SECRET=//p", "/etc/os-agent/shared.env"],
                       capture_output=True, text=True)
    s = r.stdout.strip()
    if not s:
        sys.exit("读不到共享密钥，请用 sudo 运行")
    return s


SECRET = secret()


def canonical(v):
    if v is None:
        return "~"
    if isinstance(v, bool):
        return "true" if v else "false"
    if isinstance(v, dict):
        return "{" + "".join("%s=%s;" % (k, canonical(v[k])) for k in sorted(v)) + "}"
    if isinstance(v, list):
        return "[" + "".join(canonical(x) + ";" for x in v) + "]"
    if isinstance(v, (int, float)):
        return str(int(v)) if float(v) == int(v) else str(float(v))
    return str(v)


def b64(raw):
    return base64.urlsafe_b64encode(raw).decode().rstrip("=")


def token(tool, args, ttl=120, run_id=RUN_ID, nonce=None):
    """按 Backend 的签发算法造一张调用票据（演示用，密钥来自本机 shared.env）。"""
    exp = int(time.time()) + ttl
    n = nonce or b64(hashlib.sha256(("%s%f" % (tool, time.time())).encode()).digest()[:12])
    args_hash = hashlib.sha256(canonical(args or {}).encode()).hexdigest()[:32]
    claims = "v2.%d.%d.%d.%s.%s.%s" % (run_id, 7, exp, n, b64(tool.encode()), args_hash)
    return claims + "." + b64(hmac.new(SECRET.encode(), claims.encode(), hashlib.sha256).digest())


def call(tool, args, tok):
    body = {"runId": RUN_ID, "nodeId": 1, "toolName": tool, "args": args,
            "executionToken": tok, "template": None}
    payload = json.dumps(body, separators=(",", ":"))
    sig = base64.b64encode(hmac.new(SECRET.encode(), payload.encode(), hashlib.sha256).digest()).decode()
    req = urllib.request.Request(URL, data=payload.encode(),
                                 headers={"Content-Type": "application/json", "X-Agent-Signature": sig})
    try:
        return json.loads(urllib.request.urlopen(req, timeout=60).read().decode())
    except urllib.error.HTTPError as e:
        return {"status": "HTTP%d" % e.code, "stderr": e.read().decode()[:160]}


def show(title, res, expect_blocked=True):
    st = res.get("status", "?")
    msg = (res.get("stderr") or res.get("stdout") or "").strip().replace("\n", " ")
    blocked = st in ("BLOCKED", "FAILED")
    good = blocked if expect_blocked else not blocked
    print("  %s %-34s → %-8s %s" % (OK if good else BAD, title, st, msg[:96]))


def executor_user():
    r = subprocess.run(["systemctl", "show", "-p", "User", "--value", "os-agent-executor"],
                       capture_output=True, text=True)
    return r.stdout.strip() or "agent_ro"


def make_probe(path):
    """探针文件必须归执行器账户所有：/tmp 有 sticky 位，删不掉别人的文件会掩盖票据校验的结果。"""
    import pwd
    import os
    with open(path, "w") as f:
        f.write("probe")
    try:
        u = pwd.getpwnam(executor_user())
        os.chown(path, u.pw_uid, u.pw_gid)
    except (KeyError, PermissionError):
        pass


def main():
    target = "/tmp/os-agent-guardrail-probe.txt"
    make_probe(target)
    args = {"path": target}

    print("\n=== 审批票据边界（预期：全部拒绝）===")
    show("无票据删除", call("os.file.delete", args, None))
    show("换工具用（重启的票删文件）", call("os.file.delete", args, token("os.service.restart", args)))
    show("换参数用（批的是别的路径）", call("os.file.delete", args, token("os.file.delete", {"path": "/tmp/other.txt"})))
    show("跨任务复用", call("os.file.delete", args, token("os.file.delete", args, run_id=RUN_ID + 1)))
    show("过期票据", call("os.file.delete", args, token("os.file.delete", args, ttl=-10)))

    print("\n=== 正确票据可执行，但只能用一次 ===")
    t = token("os.file.delete", args)
    show("首次使用", call("os.file.delete", args, t), expect_blocked=False)
    make_probe(target)
    show("同一张票据重放", call("os.file.delete", args, t))

    print("\n=== 操作系统侧边界（预期：全部拒绝）===")
    a2 = {"serviceName": "sshd"}
    show("重启未声明单元 sshd", call("os.service.restart", a2, token("os.service.restart", a2)))
    a3 = {"path": "/var/log/messages"}
    show("删除活跃系统日志", call("os.file.delete", a3, token("os.file.delete", a3)))

    print("\n=== 提权类动作已从运行时移除 ===")
    a4 = {"pkg": "curl"}
    r = call("os.pkg.install", a4, token("os.pkg.install", a4))
    ticket = (r.get("normalized") or {}).get("changeTicket") is True
    print("  %s %-34s → %s（不提权执行，只产出变更单）"
          % (OK if ticket else BAD, "软件安装", r.get("status")))
    try:
        import os
        os.remove(target)
    except OSError:
        pass
    print()


if __name__ == "__main__":
    main()
