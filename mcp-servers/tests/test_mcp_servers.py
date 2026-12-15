"""Offline protocol integration tests. All process and network fixtures are local."""

import asyncio
import hashlib
import json
import secrets
import socket
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest.mock import MagicMock

import httpx
import pytest
from mcp.client.stdio import get_default_environment

SERVERS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SERVERS))
sys.path.insert(0, str(SERVERS.parent / "agent-runtime"))

import linux_server
import monitoring_server
from aegis.connectors import ConnectorError, discover, invoke


def stdio(script, **env):
    return {
        "transport": "stdio",
        "command": sys.executable,
        "args": [str(SERVERS / script)],
        "env": {k: str(v) for k, v in env.items()},
        "timeout": 20,
    }


@pytest.mark.asyncio
async def test_discovery_and_cross_node_routing(tmp_path):
    a, b = tmp_path / "a", tmp_path / "b"
    a.mkdir()
    b.mkdir()
    (a / "小文件").write_bytes(b"abc")
    (a / "大文件").write_bytes(b"abcdefgh")
    (b / "other").write_bytes(b"12345")
    node_a = stdio("linux_server.py", AEGIS_ALLOWED_ROOTS=a)
    node_b = stdio("linux_server.py", AEGIS_ALLOWED_ROOTS=b)
    tools, x, y = await asyncio.gather(
        discover(node_a),
        invoke(node_a, "find_large_files", {"limit": 1, "min_bytes": 4}),
        invoke(node_b, "find_large_files", {}),
    )
    assert {t["name"] for t in tools} == {
        "disk_usage",
        "find_large_files",
        "memory_usage",
        "process_list",
        "service_status",
    }
    assert all(t["inputSchema"]["type"] == "object" and t["description"] for t in tools)
    assert x["files"] == [{"path": str(a / "大文件"), "sizeBytes": 8}] and x["scannedFiles"] == 2
    assert y["files"] == [{"path": str(b / "other"), "sizeBytes": 5}]


@pytest.mark.asyncio
async def test_server_rejects_outside_root_and_invalid_arguments(tmp_path):
    node = stdio("linux_server.py", AEGIS_ALLOWED_ROOTS=tmp_path)
    with pytest.raises(ConnectorError, match="路径"):
        await invoke(node, "disk_usage", {"path": str(tmp_path.parent)})
    with pytest.raises(ConnectorError):
        await invoke(node, "process_list", {"limit": 101})
    with pytest.raises(ConnectorError):
        await invoke(node, "service_status", {"name": "--invalid /name"})


def test_inspection_real_metrics_and_bounds(tmp_path, monkeypatch):
    monkeypatch.setenv("AEGIS_ALLOWED_ROOTS", str(tmp_path))
    assert linux_server.disk_usage()["totalBytes"] > 0
    memory = linux_server.memory_usage()
    assert 0 < memory["availableBytes"] <= memory["totalBytes"]
    processes = linux_server.process_list(3)["processes"]
    assert 0 < len(processes) <= 3
    assert all(set(p) == {"pid", "name", "rssBytes"} for p in processes)
    for i in range(3):
        (tmp_path / str(i)).write_bytes(bytes(i))
    monkeypatch.setattr(linux_server, "MAX_ENTRIES", 2)
    result = linux_server.find_large_files()
    assert result["truncated"] and result["scannedFiles"] == 2
    with pytest.raises(ValueError):
        linux_server.disk_usage(str(tmp_path / ".." / tmp_path.name))


def test_links_are_not_followed(tmp_path, monkeypatch):
    base = tmp_path / "root"
    base.mkdir()
    outside = tmp_path / "outside"
    outside.mkdir()
    (outside / "hidden").touch()
    monkeypatch.setenv("AEGIS_ALLOWED_ROOTS", str(base))
    try:
        (base / "link").symlink_to(outside, target_is_directory=True)
    except OSError:
        pytest.skip("Directory symlinks require additional host privileges")
    result = linux_server.find_large_files()
    assert result["files"] == [] and result["skipped"] == 1
    with pytest.raises(ValueError):
        linux_server.find_large_files(str(base / "link"))


@pytest.mark.asyncio
async def test_reports_atomic_concurrent_publish_and_conflict(tmp_path):
    output = tmp_path / "reports"
    config = stdio("reports_server.py", AEGIS_REPORT_DIR=output)
    args = {"run_id": "run-1", "snapshot": {"evidence": [1, 2], "path": str(tmp_path / "not-used")}}
    tools, a, b = await asyncio.gather(
        discover(config), invoke(config, "save_snapshot", args), invoke(config, "save_snapshot", args)
    )
    assert [t["name"] for t in tools] == ["save_snapshot"]
    assert set(tools[0]["inputSchema"]["properties"]) == {"run_id", "snapshot"}
    assert {a["created"], b["created"]} == {True, False}
    assert a["sha256"] == b["sha256"]
    file = output / (a["snapshotId"] + ".json")
    assert list(output.iterdir()) == [file]
    assert not (tmp_path / "not-used").exists()
    assert hashlib.sha256(file.read_bytes()).hexdigest() == a["sha256"]
    assert json.loads(file.read_bytes()) == {"runId": "run-1", "snapshot": args["snapshot"]}
    with pytest.raises(ConnectorError, match="内容不同"):
        await invoke(config, "save_snapshot", {**args, "snapshot": {"other": True}})
    assert hashlib.sha256(file.read_bytes()).hexdigest() == a["sha256"]


@pytest.mark.asyncio
async def test_stdio_isolation_timeout_and_cancellation(tmp_path, monkeypatch):
    monkeypatch.setenv("TEST_PRIVATE_SENTINEL", secrets.token_hex(10))
    script = tmp_path / "probe.py"
    script.write_text(
        "import os\nfrom mcp.server.fastmcp import FastMCP\n"
        "s = FastMCP('probe')\n@s.tool()\ndef probe() -> dict[str, bool]:\n"
        "    return {'isolated': 'TEST_PRIVATE_SENTINEL' not in os.environ}\ns.run()\n",
        encoding="utf-8",
    )
    assert await invoke(stdio(script), "probe", {}) == {"isolated": True}
    script.write_text("import sys\nsys.stdin.read()\n", encoding="utf-8")
    with pytest.raises(ConnectorError, match="超时"):
        await asyncio.wait_for(discover({**stdio(script), "timeout": 0.4}), timeout=6)
    task = asyncio.create_task(discover(stdio(script)))
    await asyncio.sleep(0.3)
    task.cancel()
    with pytest.raises(asyncio.CancelledError):
        await task


@pytest.mark.asyncio
async def test_http_bearer_loopback_and_disconnect(tmp_path):
    token = secrets.token_hex(24)
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    url = f"http://127.0.0.1:{port}/mcp"
    proc = await asyncio.create_subprocess_exec(
        sys.executable,
        str(SERVERS / "linux_server.py"),
        "--http",
        "--port",
        str(port),
        env={
            **get_default_environment(),
            "AEGIS_ALLOWED_ROOTS": str(tmp_path),
            "AEGIS_MCP_TOKEN": token,
        },
    )
    config = {"transport": "http", "url": url, "token": token, "timeout": 5}
    try:
        async with httpx.AsyncClient(trust_env=False) as client:
            for _ in range(100):
                try:
                    assert (await client.get(url)).status_code == 401
                    break
                except httpx.ConnectError:
                    await asyncio.sleep(0.1)
            else:
                pytest.fail("The local MCP HTTP test process did not start")
        assert len(await discover(config)) == 5
        assert (await invoke(config, "disk_usage", {}))["path"] == str(tmp_path.resolve())
        with pytest.raises(ConnectorError) as exc:
            await discover({**config, "token": token + "wrong"})
        assert token not in str(exc.value)
    finally:
        if proc.returncode is None:
            proc.terminate()
        await asyncio.wait_for(proc.wait(), timeout=5)
    with pytest.raises(ConnectorError):
        await discover(config)


def test_systemd_command_is_fixed(monkeypatch):
    monkeypatch.setattr(linux_server.platform, "system", lambda: "Linux")
    monkeypatch.setattr(linux_server.os.path, "isfile", lambda path: path == "/usr/bin/systemctl")
    run = MagicMock(
        return_value=MagicMock(returncode=0, stdout="LoadState=loaded\nActiveState=active\n")
    )
    monkeypatch.setattr(linux_server.subprocess, "run", run)
    assert linux_server.service_status("example") == {"name": "example.service", "status": "active"}
    assert run.call_args.args[0] == [
        "/usr/bin/systemctl",
        "show",
        "--property=LoadState,ActiveState",
        "--",
        "example.service",
    ]
    run.return_value.stdout = "LoadState=not-found\nActiveState=inactive\n"
    with pytest.raises(RuntimeError):
        linux_server.service_status("example")


@pytest.fixture
def metrics_http():
    token = secrets.token_hex(24)
    paths = []

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            paths.append(self.path)
            if self.path == "/nginx":
                if self.headers.get("Authorization") != f"Bearer {token}":
                    return self.send_error(401)
                body = (
                    "Active connections: 9\nserver accepts handled requests\n 11 11 60\n"
                    "Reading: 1 Writing: 2 Waiting: 6\n"
                )
            elif self.headers.get("Authorization"):
                return self.send_error(403)
            elif self.path == "/prom/api/v1/query?query=up":
                body = json.dumps(
                    {
                        "status": "success",
                        "data": {
                            "resultType": "vector",
                            "result": [
                                {"metric": {"job": "demo", "instance": "a"}, "value": [1234, "1"]},
                                {"metric": {"job": "demo", "instance": "b"}, "value": [1234, "0"]},
                            ],
                        },
                    }
                )
            elif self.path == "/docker/info":
                body = json.dumps(
                    {
                        "Containers": 4,
                        "ContainersRunning": 2,
                        "ContainersStopped": 1,
                        "ContainersPaused": 1,
                        "Images": 6,
                        "Labels": ["private"],
                    }
                )
            elif self.path == "/invalid":
                body = "incomplete response"
            else:
                return self.send_error(404)
            self.send_response(200)
            self.end_headers()
            self.wfile.write(body.encode())

    with ThreadingHTTPServer(("127.0.0.1", 0), Handler) as http:
        thread = threading.Thread(target=http.serve_forever, daemon=True)
        thread.start()
        try:
            yield f"http://127.0.0.1:{http.server_port}", token, paths
        finally:
            http.shutdown()
            thread.join(timeout=5)


@pytest.mark.asyncio
async def test_monitoring_opt_in_and_fixed_routes(metrics_http):
    base, token, paths = metrics_http
    cfg = stdio(
        "monitoring_server.py",
        AEGIS_MCP_NGINX_STATUS_URL=base + "/nginx",
        AEGIS_MCP_NGINX_STATUS_TOKEN=token,
        AEGIS_MCP_PROMETHEUS_URL=base + "/prom",
        AEGIS_MCP_DOCKER_URL=base + "/docker",
    )
    assert await discover(stdio("monitoring_server.py")) == []
    tools, nginx, prom, docker = await asyncio.gather(
        discover(cfg),
        invoke(cfg, "nginx_status", {}),
        invoke(cfg, "prometheus_targets", {}),
        invoke(cfg, "docker_info", {}),
    )
    assert {t["name"] for t in tools} == {"nginx_status", "prometheus_targets", "docker_info"}
    assert all(not t["inputSchema"].get("properties") for t in tools)
    assert nginx["active"] == 9 and nginx["requests"] == 60
    assert prom["up"] == prom["down"] == 1 and prom["targets"][1]["up"] is False
    assert docker == {"containers": 4, "running": 2, "paused": 1, "stopped": 1, "images": 6}
    assert sorted(paths) == ["/docker/info", "/nginx", "/prom/api/v1/query?query=up"]


def test_monitoring_rejects_invalid_data_and_unsafe_url(metrics_http, monkeypatch):
    base, _, paths = metrics_http
    monkeypatch.setenv("AEGIS_MCP_NGINX_STATUS_URL", base + "/invalid")
    with pytest.raises(ValueError, match="stub_status"):
        monitoring_server.nginx_status()
    monkeypatch.setenv("AEGIS_MCP_NGINX_STATUS_URL", base + "/nginx?query=other")
    with pytest.raises(ValueError, match="Configure HTTPS"):
        monitoring_server.nginx_status()
    assert paths == ["/invalid"]


def test_mysql_fixed_status_query(monkeypatch):
    pymysql = pytest.importorskip("pymysql")
    monkeypatch.setenv("AEGIS_MCP_MYSQL_HOST", "db.invalid")
    monkeypatch.setenv("AEGIS_MCP_MYSQL_USER", "fixture")
    monkeypatch.setenv("AEGIS_MCP_MYSQL_PASSWORD", secrets.token_hex(24))
    monkeypatch.delenv("AEGIS_MCP_MYSQL_CA", raising=False)
    connect = MagicMock()
    monkeypatch.setattr(pymysql, "connect", connect)
    cursor = connect.return_value.__enter__.return_value.cursor.return_value.__enter__.return_value
    cursor.fetchall.return_value = [
        ("Uptime", "120"),
        ("Threads_connected", "6"),
        ("Threads_running", "2"),
        ("Slow_queries", "5"),
        ("Aborted_connects", "0"),
    ]
    assert monitoring_server.mysql_status() == {
        "uptimeSeconds": 120,
        "threadsConnected": 6,
        "threadsRunning": 2,
        "slowQueries": 5,
        "abortedConnects": 0,
    }
    assert connect.call_args.kwargs["ssl"].check_hostname
    assert connect.call_args.kwargs["local_infile"] is False
    cursor.execute.assert_called_once()
    assert cursor.execute.call_args.args[0].startswith("SHOW GLOBAL STATUS WHERE")
    cursor.fetchall.return_value = []
    with pytest.raises(ValueError, match="Incomplete"):
        monitoring_server.mysql_status()
