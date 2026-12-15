"""Integration tests. Only network and MCP endpoints are replaced in the fast suite."""

import asyncio
import json
import secrets
import sqlite3
import time
from concurrent.futures import ThreadPoolExecutor

import httpx
import pytest
from fastapi.testclient import TestClient

from aegis import connectors, model
from aegis.api import create_app
from aegis.config import Settings
from aegis.store import now

PERMISSIONS = "chat:send,tool:exec:read,tool:exec:change,tool:manage,approval:approve,report:export"


def auth(s, user="1", perms=PERMISSIONS):
    return {"Authorization": "Bearer " + s.token, "X-Aegis-User": user, "X-Aegis-Permissions": perms}


def client(s):
    return TestClient(create_app(s), headers=auth(s))


@pytest.fixture
def settings(tmp_path, monkeypatch):
    monkeypatch.setenv("AGENT_RUNTIME_TOKEN", secrets.token_hex(32))
    monkeypatch.setenv("AEGIS_DATA_DIR", str(tmp_path))
    for key in (
        "AEGIS_LLM_MODEL",
        "AEGIS_LLM_API_KEY",
        "AEGIS_LLM_BASE_URL",
        "AEGIS_SERVERS_FILE",
        "AEGIS_ALLOWED_ROOTS",
    ):
        monkeypatch.delenv(key, raising=False)
    s = Settings.load()
    s.servers.append(
        {
            **s.servers[0],
            "id": "another",
            "nodeId": "remote",
            "transport": "http",
            "url": "https://example.invalid/mcp",
        }
    )
    return s


@pytest.fixture
def fake(monkeypatch):
    calls = []

    async def discover(cfg):
        names = cfg["read"] or ["save_snapshot"]
        return [
            {
                "name": name,
                "description": "test",
                "inputSchema": {
                    "type": "object",
                    "properties": {
                        "path": {"type": "string"},
                        "limit": {"type": "integer"},
                        "name": {"type": "string"},
                    }
                    if name != "save_snapshot"
                    else {"run_id": {"type": "string"}, "snapshot": {"type": "object"}},
                },
            }
            for name in [*names, "unauthorized"]
        ]

    async def invoke(cfg, name, args):
        calls.append((cfg["id"], name, args))
        return {
            "path": "/data",
            "usedPercent": 42,
            "freeBytes": 321,
            "files": [],
            "scannedFiles": 13,
            "skipped": 0,
            "processes": [{"name": "python"}],
            "truncated": False,
            "snapshotId": "saved",
        }

    monkeypatch.setattr(connectors, "discover", discover)
    monkeypatch.setattr(connectors, "invoke", invoke)
    return calls


def begin(c, flow="disk-check", node="local"):
    body = (
        {"mode": "workflow", "nodeId": node, "workflowId": flow}
        if flow
        else {"mode": "agent", "nodeId": node, "input": "检查磁盘"}
    )
    r = c.post("/v2/runs", json=body)
    assert r.status_code == 200, r.text
    return "/v2/runs/" + r.json()["id"]


def wait(c, url, status="SUCCEEDED", timeout=10):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        run = c.get(url).json()
        if run["status"] not in {"QUEUED", "RUNNING"} or run["status"] == status:
            assert run["status"] == status, run.get("error") or run["status"]
            return run
        time.sleep(0.02)
    pytest.fail("run timeout")


def approval(c):
    url = begin(c, "save-report")
    run = wait(c, url, "WAITING_APPROVAL", 40)
    return url, {"approvalId": run["approval"]["id"], "decision": "approve"}


def test_real_servers(settings):
    settings.servers.pop()
    (settings.data / "inspection" / "case.txt").write_text("test")
    with client(settings) as c:
        assert [s["status"] for s in c.get("/v2/catalog").json()["servers"]] == ["ONLINE", "ONLINE"]
        run = wait(c, begin(c), timeout=50)
        assert "case.txt" in run["answer"]
        url, body = approval(c)
        assert not list((settings.data / "reports").glob("*.json"))
        assert c.post(url + "/decision", json=body).is_success
        saved = wait(c, url, timeout=35)
        assert "快照已保存" in saved["answer"]
        files = list((settings.data / "reports").glob("*.json"))
        assert len(files) == 1 and json.loads(files[0].read_text("utf-8"))["runId"] == saved["id"]


def test_proxy_contract(settings, fake):
    with client(settings) as c:
        assert c.get("/v2/catalog", headers={"Authorization": "Bearer bad"}).status_code == 401
        assert c.get("/v2/catalog", headers={"X-Aegis-User": "bad"}).status_code == 401
        cat = c.get("/v2/catalog").json()
        assert not cat["modelAvailable"] and "unauthorized" not in str(cat)
        assert (
            c.post("/v2/runs", json={"mode": "agent", "nodeId": "local", "input": "状态"}).status_code
            == 409
        )
        assert (
            c.post(
                "/v2/runs",
                json={"mode": "workflow", "nodeId": "local", "workflowId": "disk-check", "command": "x"},
            ).status_code
            == 422
        )
        url = begin(c)
        run = wait(c, url)
        assert "42%" in run["answer"] and fake[1][2] == {"path": "/data", "limit": 10}
        assert not any(k.startswith("_") for k in run)
        assert c.get(url, headers=auth(settings, "2")).status_code == 404
        assert c.get("/v2/runs", headers=auth(settings, "2")).json() == []
        assert c.get(url, headers=auth(settings, "2", "audit:view")).is_success
        assert c.get(url + "/report", headers=auth(settings, "1", "")).status_code == 403
        report = c.get(url + "/report")
        assert "text/markdown" in report.headers["Content-Type"] and "42%" in report.text
        events = c.get(url + "/events?after=2")
        assert [
            json.loads(line[6:]) for line in events.text.splitlines() if line.startswith("data: ")
        ] == run["events"][2:]
        assert c.post(url + "/cancel").status_code == 409


def test_approval_restart_and_race(settings, fake):
    with client(settings) as c:
        url, body = approval(c)
        assert len(fake) == 2
    with client(settings) as c:
        assert wait(c, url, "WAITING_APPROVAL")["approval"]["id"] == body["approvalId"]
        assert c.post(url + "/decision", headers=auth(settings, "2", ""), json=body).status_code == 403
        assert c.post(url + "/decision", json={**body, "approvalId": "wrong"}).status_code == 409
        with ThreadPoolExecutor(2) as pool:
            codes = list(pool.map(lambda _: c.post(url + "/decision", json=body).status_code, range(2)))
        assert sorted(codes) == [200, 409]
        assert len(wait(c, url)["events"]) > 8
        assert [t[1] for t in fake] == ["disk_usage", "memory_usage", "save_snapshot"]
        assert len(fake[2][2]["snapshot"]["observations"]) == 2


def test_expired(settings, fake):
    settings.approval_ttl = 0.2
    with client(settings) as c:
        url, body = approval(c)
        time.sleep(0.25)
        assert c.post(url + "/decision", json=body).status_code == 409
        wait(c, url, "EXPIRED")
        assert len(fake) == 2


def test_permissions_and_reject(settings, fake):
    with client(settings) as c:
        headers = auth(settings, "3", "chat:send,tool:exec:read")
        assert (
            c.post(
                "/v2/runs",
                headers=headers,
                json={"mode": "workflow", "nodeId": "local", "workflowId": "save-report"},
            ).status_code
            == 403
        )
        assert c.post("/v2/servers/linux/disable", headers=headers).status_code == 403
        url, body = approval(c)
        assert c.post(url + "/decision", json={**body, "decision": "reject"}).is_success
        wait(c, url, "REJECTED")
        assert len(fake) == 2


def test_disable_and_changed_target(settings, fake):
    with client(settings) as c:
        url, body = approval(c)
        assert c.post("/v2/servers/reports/disable").json()["tools"] == []
        assert c.post(url + "/decision", json=body).status_code == 409
    settings.servers[1]["env"]["AEGIS_REPORT_DIR"] = "changed"
    with client(settings) as c:
        assert c.get("/v2/catalog").json()["servers"][1]["status"] == "DISABLED"
        assert c.post("/v2/servers/reports/enable").json()["status"] == "ONLINE"
        assert c.post(url + "/decision", json=body).status_code == 409
        assert c.post(url + "/cancel").json()["status"] == "CANCELLED"
        assert len(fake) == 2


def test_custom_workflows(settings, fake):
    with client(settings) as c:
        url = "/v2/workflows"
        steps = [
            {"serverId": "another", "tool": "process_list", "args": {}},
            {
                "serverId": "another",
                "tool": "service_status",
                "args": {"name": "$steps.0.processes.0.name"},
            },
        ]
        body = {"id": "custom", "name": "remote", "nodeId": "remote", "steps": steps}
        for invalid in (
            {"nodeId": "local"},
            {"steps": steps[::-1]},
            {"steps": [{**steps[0], "tool": "unauthorized"}]},
            {"steps": [{**steps[0], "args": {"limit": "x"}}]},
            {"nodeId": "local", "steps": [{"serverId": "reports", "tool": "save_snapshot", "args": {}}]},
        ):
            assert c.post(url, json={**body, **invalid}).status_code == 400
        assert c.post(url, json=body).is_success
        assert c.post(url, json=body).status_code == 409
        wait(c, begin(c, "custom", "remote"))
        assert fake[-1] == ("another", "service_status", {"name": "python"})
        assert c.delete(url + "/custom").is_success
        assert c.delete(url + "/disk-check").status_code == 409
        steps[1]["args"]["name"] = "$steps.0.noSuchField"
        assert c.post(url, json=body).is_success
        assert "不存在" in wait(c, begin(c, "custom", "remote"), "FAILED")["error"]


@pytest.mark.parametrize("writing", [True, False])
def test_crash_checkpoints(settings, fake, writing):
    with client(settings) as c:
        url = begin(c, "health-check")
        run = wait(c, url)
    with sqlite3.connect(settings.data / "runtime.sqlite3") as db:
        row = json.loads(db.execute("SELECT body FROM runs WHERE id=?", (run["id"],)).fetchone()[0])
        row.update(
            status="RUNNING", _writing=writing, _next=2, _evidence=row["_evidence"][:2], updatedAt=now()
        )
        row.pop("answer")
        db.execute("UPDATE runs SET status='RUNNING',body=? WHERE id=?", (json.dumps(row), run["id"]))
    fake.clear()
    with client(settings) as c:
        wait(c, url, "NEEDS_REVIEW" if writing else "SUCCEEDED")
        assert [v[1] for v in fake] == ([] if writing else ["process_list"])


@pytest.mark.parametrize("failure", ["cancel", "timeout", "offline", "write"])
def test_failures(settings, fake, monkeypatch, failure):
    original = connectors.invoke

    async def invoke(cfg, name, args):
        if failure == "write":
            if name == "save_snapshot":
                raise connectors.ConnectorError("写入超时")
            return await original(cfg, name, args)
        if failure == "offline":
            raise OSError("sensitive")
        await asyncio.sleep(30)

    monkeypatch.setattr(connectors, "invoke", invoke)
    if failure == "timeout":
        settings.timeout = 0.15
    with client(settings) as c:
        if failure == "write":
            url, body = approval(c)
            c.post(url + "/decision", json=body)
            wait(c, url, "NEEDS_REVIEW")
        elif failure == "cancel":
            url = begin(c)
            wait(c, url, "RUNNING")
            assert c.post(url + "/cancel").is_success
            wait(c, url, "CANCELLED")
        else:
            run = wait(c, begin(c), "FAILED")
            assert "sensitive" not in run["error"] and not run.get("answer")


@pytest.mark.parametrize(
    "case", ["valid", "fake", "repeat", "forbidden", "wrongargs", "tokens", "turns", "http", "citation"]
)
def test_native_calls(settings, monkeypatch, fake, case):
    settings.model = "local"
    settings.base_url = "https://example.invalid/v1"
    settings.api_key = secrets.token_hex()
    if case == "tokens":
        settings.max_tokens = 5
    if case == "turns":
        settings.max_turns = 1
    requests = []

    def handler(req):
        assert req.url.path == "/v1/chat/completions"
        body = json.loads(req.content)
        assert "save_snapshot" not in req.content.decode()
        requests.append(body)
        if case == "http":
            return httpx.Response(503, text=settings.api_key)
        if case == "fake" or len(requests) > 1 and case != "repeat":
            message = {"content": "使用率 42% " + ("[E9]" if case == "citation" else "[E1]")}
        else:
            name = (
                "reports__save_snapshot" if case == "forbidden" else body["tools"][0]["function"]["name"]
            )
            message = {
                "tool_calls": [
                    {
                        "id": str(len(requests)),
                        "type": "function",
                        "function": {
                            "name": name,
                            "arguments": '{"limit":"x"}' if case == "wrongargs" else "{}",
                        },
                    }
                ]
            }
        return httpx.Response(
            200, json={"choices": [{"message": message}], "usage": {"total_tokens": 101}}
        )

    original = httpx.AsyncClient
    monkeypatch.setattr(
        model.httpx,
        "AsyncClient",
        lambda **kwargs: original(transport=httpx.MockTransport(handler), **kwargs),
    )
    with client(settings) as c:
        run = wait(c, begin(c, None), "SUCCEEDED" if case == "valid" else "FAILED")
        assert settings.api_key not in str(run)
        if case == "valid":
            assert "[E1]" in run["answer"] and len(fake) == 1 and len(requests) == 2
            assert requests[-1]["messages"][-1]["role"] == "tool"
        else:
            assert not run.get("answer") and len(fake) <= 1
