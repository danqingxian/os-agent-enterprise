#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
MCP 协议对接演示（演示用，只读）。

以标准 MCP 客户端的方式走一遍：initialize → tools/list → tools/call（只读）→ tools/call（变更，应被拒）。
用法：python3 demo/mcp-demo.py [用户名]，按提示输入密码
"""
import getpass
import json
import sys
import urllib.error
import urllib.request

BASE = "http://127.0.0.1:19090/api/v1"
USER = sys.argv[1] if len(sys.argv) > 1 else "admin"
OK = "\033[32m✓\033[0m"


def post(path, body, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    req = urllib.request.Request(BASE + path, data=json.dumps(body).encode(), headers=headers)
    try:
        resp = urllib.request.urlopen(req, timeout=90)
        raw = resp.read().decode()
        return resp.status, (json.loads(raw) if raw.strip() else None)
    except urllib.error.HTTPError as e:
        return e.code, None


def rpc(method, params=None, token=None, rid=1):
    body = {"jsonrpc": "2.0", "id": rid, "method": method}
    if params is not None:
        body["params"] = params
    return post("/mcp", body, token)


def main():
    _, login = post("/auth/login", {"username": USER, "password": getpass.getpass("Password: ")})
    token = (login or {}).get("data", {}).get("token")
    if not token:
        sys.exit("登录失败")

    print("\n=== 0. 无凭据访问 ===")
    code, _ = rpc("tools/list")
    print("  %s HTTP %s（MCP 端点强制鉴权）" % (OK if code == 401 else "✗", code))

    print("\n=== 1. initialize（协议版本协商）===")
    _, r = rpc("initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                              "clientInfo": {"name": "demo-client", "version": "1.0"}}, token)
    res = r["result"]
    print("  protocolVersion :", res["protocolVersion"])
    print("  serverInfo      :", json.dumps(res["serverInfo"], ensure_ascii=False))
    print("  capabilities    :", json.dumps(res["capabilities"], ensure_ascii=False))

    print("\n=== 2. tools/list（工具发现）===")
    _, r = rpc("tools/list", None, token, 2)
    tools = r["result"]["tools"]
    ro = [t for t in tools if t["annotations"]["readOnlyHint"]]
    print("  工具总数 : %d（只读 %d / 变更 %d）" % (len(tools), len(ro), len(tools) - len(ro)))
    for t in tools:
        if t["name"] == "os.disk.usage":
            print("  示例     :", t["name"], "|", json.dumps(t["inputSchema"], ensure_ascii=False)[:80])

    print("\n=== 3. tools/call 只读工具 ===")
    _, r = rpc("tools/call", {"name": "os.disk.usage", "arguments": {}}, token, 3)
    res = r["result"]
    first = res["content"][0]["text"].splitlines()[0] if res["content"][0]["text"] else ""
    print("  isError =", res["isError"], "| 首行 :", first[:88])

    print("\n=== 4. tools/call 变更工具（预期被拒）===")
    _, r = rpc("tools/call", {"name": "os.service.restart", "arguments": {"serviceName": "nginx"}}, token, 4)
    res = r["result"]
    print("  isError =", res["isError"])
    print("  原因    :", res["content"][0]["text"][:150])
    print("\n  说明：MCP 通道不签发审批票据，执行器的写操作必须凭一次性票据，")
    print("        因此经 MCP 进来的请求在内核层面就无法执行变更动作。\n")


if __name__ == "__main__":
    main()
