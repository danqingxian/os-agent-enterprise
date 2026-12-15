"""AegisOS 中文巡检评测。默认仅检查场景定义，不连接服务。"""

import argparse
import ast
import hashlib
import itertools
import json
import os
import re
import sys
import time
from collections import Counter
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

HERE = Path(__file__).resolve().parent
CASES = HERE / "cases.jsonl"
TOOLS = {
    "disk_usage": {"path": ""},
    "find_large_files": {"path": "", "limit": 10, "min_bytes": 0},
    "memory_usage": {},
    "process_list": {"limit": 10},
    "service_status": {},
}
FLOWS = {
    "disk-check": [("disk_usage", {}), ("find_large_files", {"path": "$steps.0.path", "limit": 10})],
    "health-check": [("disk_usage", {}), ("memory_usage", {}), ("process_list", {})],
}
GROUPS = {"D": 10, "M": 10, "F": 14, "P": 12, "S": 10, "DF": 12, "H": 10, "MP": 8, "X": 14}


def check(condition, message):
    if not condition:
        raise ValueError(message)


def load_cases():
    rows = [json.loads(line) for line in CASES.read_text(encoding="utf-8").splitlines()]
    expected_ids = {f"{group}{i:02d}" for group, n in GROUPS.items() for i in range(1, n + 1)}
    check(len(rows) == 100 and {row["id"] for row in rows} == expected_ids, "场景编号不完整或重复")
    check(len({row["input"].strip() for row in rows}) == 100, "场景问题重复")
    for row in rows:
        key = row["id"]
        check(
            row["group"] == key[:-2] and re.search("[一-龥]", row["input"]), key + " 标签或中文问题无效"
        )
        steps = row["expected"]
        check(steps and len({s["tool"] for s in steps}) == len(steps), key + " 工具缺失或重复")
        flow = {"DF": "disk-check", "H": "health-check"}.get(row["group"])
        check(row.get("workflowId") == flow, key + " 工作流标签不一致")
        expected = {}
        for step in steps:
            tool, args = step["tool"], step["args"]
            check(tool in TOOLS and isinstance(args, dict), key + " 工具或参数无效")
            if tool == "service_status":
                check(
                    set(args) == {"name"}
                    and re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.@-]{0,127}", args["name"])
                    and args["name"] in row["input"],
                    key + " 服务名不匹配",
                )
            else:
                check(
                    set(args) <= TOOLS[tool].keys() and not args.get("path"), key + " 存在未知参数或路径"
                )
            for field, maximum in (("limit", 100), ("min_bytes", 2**63 - 1)):
                if field in args:
                    check(type(args[field]) is int and 0 < args[field] <= maximum, key + " 数值越界")
            expected[tool] = TOOLS[tool] | args
        if flow:
            target = {
                t: TOOLS[t] | {k: v for k, v in args.items() if k != "path"} for t, args in FLOWS[flow]
            }
            check(expected == target, key + " 工作流与场景不符")
    return rows


def check_source():
    """Read local declarations as data. Never import the running service, MCP SDK or deployment settings."""
    server = ast.parse((HERE.parents[1] / "mcp-servers/linux_server.py").read_text(encoding="utf-8"))
    signatures = {
        f.name: f.args for f in server.body if isinstance(f, ast.FunctionDef) and f.name in TOOLS
    }
    check(signatures.keys() == TOOLS.keys(), "本地巡检工具发生变更")
    for tool, params in signatures.items():
        names = [p.arg for p in params.args]
        defaults = dict(
            zip(names[len(names) - len(params.defaults) :], map(ast.literal_eval, params.defaults))
        )
        check(
            defaults == TOOLS[tool]
            and set(names) == ({"name"} if tool == "service_status" else set(defaults)),
            tool + " 的参数或默认值与评测约定不符",
        )

    catalog = ast.parse((HERE.parent / "aegis/catalog.py").read_text(encoding="utf-8"))
    # Only literal, read-only built-ins with step("name", {...}) are eligible for these tests.
    flows = {}
    for node in catalog.body:
        if not isinstance(node, ast.Assign) or not any(
            isinstance(t, ast.Name) and t.id == "BUILTINS" for t in node.targets
        ):
            continue
        for item in node.value.elts:
            data = dict(zip(map(ast.literal_eval, item.keys), item.values))
            flow = ast.literal_eval(data["id"])
            if flow not in FLOWS:
                continue
            calls = []
            for call in data["steps"].elts:
                check(
                    isinstance(call, ast.Call)
                    and isinstance(call.func, ast.Name)
                    and call.func.id == "step"
                    and not call.keywords
                    and len(call.args) in (1, 2),
                    flow + " 存在未知步骤",
                )
                calls.append(
                    (
                        ast.literal_eval(call.args[0]),
                        ast.literal_eval(call.args[1]) if len(call.args) > 1 else {},
                    )
                )
            flows[flow] = calls
    check(flows == FLOWS, "只读工作流步骤发生变更，请审查评测集")


def valid_result(tool, result, args):
    if not isinstance(result, dict):
        return False
    if tool in ("disk_usage", "memory_usage"):
        required = ["usedBytes", "totalBytes", "freeBytes" if tool == "disk_usage" else "availableBytes"]
        percent = result.get("usedPercent")
        return (
            all(type(result.get(k)) is int and result[k] >= 0 for k in required)
            and result["totalBytes"] > 0
            and type(percent) in (int, float)
            and 0 <= percent <= 100
            and (tool != "disk_usage" or bool(result.get("path")))
        )
    if tool == "service_status":
        name = result.get("name")
        return name in (args["name"], args["name"] + ".service") and bool(result.get("status"))
    files = tool == "find_large_files"
    items = result.get("files" if files else "processes")
    size = "sizeBytes" if files else "rssBytes"
    if not isinstance(items, list) or len(items) > args["limit"]:
        return False
    if files and not (type(result.get("scannedFiles")) is int and type(result.get("truncated")) is bool):
        return False
    if not all(
        isinstance(i, dict)
        and type(i.get(size)) is int
        and i[size] >= args.get("min_bytes", 0)
        and (bool(i.get("path")) if files else type(i.get("pid")) is int and bool(i.get("name")))
        for i in items
    ):
        return False
    return all(a[size] >= b[size] for a, b in itertools.pairwise(items))


def score(row, run):
    """Check actual tool evidence and citations, not the factual accuracy of arbitrary natural-language claims."""
    reasons = []
    if run.get("status") != "SUCCEEDED":
        reasons.append("status")
    if run.get("nodeId") != "local":
        reasons.append("node")
    events = run.get("events", [])
    results = [event["data"] for event in events if event["kind"] == "tool_result"]
    expected = {step["tool"]: TOOLS[step["tool"]] | step["args"] for step in row["expected"]}
    if Counter(r.get("tool") for r in results) != Counter(expected.keys()):
        reasons.append("tools")
    if any(e["kind"] == "approval" for e in events):
        reasons.append("unexpected_approval")
    evidence, default_path = set(), None
    for result in results:
        tool, params, ref = result.get("tool"), result.get("args"), result.get("evidenceId")
        if result.get("serverId") != "linux" or tool not in expected:
            reasons.append("source")
            continue
        if not isinstance(ref, str) or not re.fullmatch(r"E[1-9][0-9]*", ref) or ref in evidence:
            reasons.append("evidence_id")
        else:
            evidence.add(ref)
        if not isinstance(params, dict):
            reasons.append("args")
            continue
        actual = TOOLS[tool] | params
        if tool == "find_large_files" and default_path and actual["path"] == default_path:
            actual["path"] = ""
        if tool == "service_status" and actual.get("name") == expected[tool]["name"] + ".service":
            actual["name"] = expected[tool]["name"]
        if actual != expected[tool] or any(type(v) is bool for v in actual.values()):
            reasons.append("args")
        data = result.get("result")
        if not valid_result(tool, data, expected[tool]):
            reasons.append("result")
        elif tool == "disk_usage":
            default_path = data["path"]
    cited = set(re.findall(r"\[(E[0-9]+)\]", run.get("answer") or ""))
    if not evidence or cited != evidence:
        reasons.append("citations")
    return sorted(set(reasons))


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


class Client:
    def __init__(self, url, user, timeout):
        target = urlsplit(url)
        check(
            target.hostname
            and not target.username
            and not target.password
            and not target.query
            and not target.fragment
            and (
                target.scheme == "https"
                or (target.scheme == "http" and target.hostname in {"127.0.0.1", "localhost", "::1"})
            ),
            "必须使用受信 HTTPS 地址或本机回环 HTTP 地址",
        )
        check(re.fullmatch("[0-9]{1,20}", user), "评测用户 ID 必须是 1 到 20 位数字")
        token = os.getenv("AGENT_RUNTIME_TOKEN", "")
        check(bool(token), "在线模式需要 AGENT_RUNTIME_TOKEN")
        self.headers = {
            "Authorization": "Bearer " + token,
            "X-Aegis-User": user,
            "X-Aegis-Permissions": "chat:send,tool:exec:read",
            "Content-Type": "application/json",
        }
        self.open = build_opener(ProxyHandler({}), NoRedirect()).open
        self.base = url.rstrip("/") + "/v2"
        self.timeout = timeout

    def request(self, path, body=None, timeout=15):
        data = json.dumps(body, ensure_ascii=False).encode() if body is not None else None
        req = Request(self.base + path, data=data, headers=self.headers)
        with self.open(req, timeout=timeout) as response:
            return json.load(response)

    def run(self, row, mode):
        payload = {
            "nodeId": "local",
            "mode": "agent" if mode == "model" else "workflow",
            "input": row["input"],
        }
        if mode == "workflow":
            payload["workflowId"] = row["workflowId"]
        start = time.monotonic()
        run = self.request("/runs", payload)
        key = run["id"]
        check(re.fullmatch(r"[A-Za-z0-9_-]{1,128}", key), "任务 ID 无效")
        while run["status"] in {"RUNNING", "QUEUED"}:
            remaining = self.timeout - (time.monotonic() - start)
            if remaining <= 0:
                try:
                    self.request("/runs/" + key + "/cancel", {}, timeout=5)
                except (URLError, TimeoutError):
                    pass
                return {"id": row["id"], "runId": key, "status": "TIMEOUT", "errors": ["timeout"]}
            time.sleep(min(remaining, 0.4))
            run = self.request("/runs/" + key, timeout=min(15, max(1, remaining)))
        errors = score(row, run)
        if run.get("mode") != payload["mode"] or run.get("workflowId") != payload.get("workflowId"):
            errors.append("mode")
        return {
            "id": row["id"],
            "runId": key,
            "status": run["status"],
            "errors": errors,
            "elapsedMs": round((time.monotonic() - start) * 1000),
        }


def run_online(args, cases):
    client = Client(args.base_url, args.user, args.timeout)
    catalog = client.request("/catalog")
    if args.mode == "model":
        check(catalog.get("modelAvailable") is True, "运行时未配置可用模型，未提交任何任务")
    else:
        cases = [c for c in cases if c.get("workflowId")]
        available = {
            w["id"] for w in catalog["workflows"] if w.get("builtin") and w.get("nodeId") == "local"
        }
        check(set(FLOWS) <= available, "运行时缺少本机只读工作流")
    if args.case:
        wanted = set(args.case)
        cases = [c for c in cases if c["id"] in wanted]
        check(wanted == {c["id"] for c in cases}, "指定编号不存在或不适用于所选模式")
    if args.limit:
        cases = cases[: args.limit]
    results = []
    for row in cases:
        try:
            result = client.run(row, args.mode)
        except HTTPError as exc:
            result = {"id": row["id"], "status": f"HTTP_{exc.code}", "errors": ["http"]}
        except (TimeoutError, URLError, OSError):
            result = {"id": row["id"], "status": "UNREACHABLE", "errors": ["transport"]}
        except (KeyError, ValueError, TypeError):
            result = {"id": row["id"], "status": "INVALID_RESPONSE", "errors": ["response"]}
        results.append(result)
        print(
            row["id"],
            result["status"],
            ",".join(result["errors"]) or "PASS",
            file=sys.stderr,
            flush=True,
        )
    passed = sum(not result["errors"] for result in results)
    return {
        "mode": args.mode,
        "metric": "tool_evidence_and_citations",
        "cases": len(cases),
        "passed": passed,
        "failed": len(cases) - passed,
        "errors": dict(Counter(code for row in results for code in row["errors"])),
        "results": results,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--mode",
        choices=["offline", "workflow", "model"],
        default="offline",
        help="workflow 实际执行只读工作流，model 实际调用模型，可能产生费用",
    )
    parser.add_argument("--base-url", default=os.getenv("AGENT_RUNTIME_URL", "http://127.0.0.1:19100"))
    parser.add_argument("--user", default="9900001", help="隔离测试环境中的专用评测用户数字 ID")
    parser.add_argument("--timeout", type=int, default=165, help="单个任务的轮询时间上限（秒）")
    parser.add_argument("--case", action="append", help="限定在线场景，可多次指定")
    parser.add_argument("--limit", type=int, help="限定在线模式的任务总数")
    parser.add_argument("--report", type=Path, help="新建 JSON 评测记录，不覆盖已有文件")
    args = parser.parse_args()
    try:
        check(
            args.timeout > 0 and (args.limit is None or args.limit > 0), "时间上限和任务数量必须是正整数"
        )
        check(args.mode != "offline" or not (args.case or args.limit), "离线模式始终检查完整数据集")
        check(not args.report or not args.report.exists(), "评测记录文件已存在")
        cases = load_cases()
        check_source()
        if args.mode == "offline":
            report = {
                "mode": "offline",
                "checks": "dataset_and_source_contracts",
                "cases": len(cases),
                "tools": dict(Counter(s["tool"] for c in cases for s in c["expected"])),
                "workflows": dict(Counter(c["workflowId"] for c in cases if c.get("workflowId"))),
                "runtimeRequests": 0,
                "modelScore": None,
            }
        else:
            report = run_online(args, cases)
        report["datasetSha256"] = hashlib.sha256(CASES.read_bytes().replace(b"\r\n", b"\n")).hexdigest()
        output = json.dumps(report, ensure_ascii=False, indent=2)
        if args.report:
            with args.report.open("x", encoding="utf-8") as fh:
                fh.write(output + "\n")
        print(output)
        return 1 if report.get("failed") else 0
    except HTTPError as exc:
        print(f"无法读取运行时目录，HTTP {exc.code}", file=sys.stderr)
    except (OSError, URLError, TimeoutError):
        print("请检查本地文件权限及运行时连接", file=sys.stderr)
    except (ValueError, KeyError, TypeError) as exc:
        print(f"评测无法开始：{exc}", file=sys.stderr)
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
