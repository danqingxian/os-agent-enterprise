"""Black-box integration on isolated ports. Requires the built backend, uv extra monitoring and Docker."""

import json
import os
import secrets
import subprocess
import sys
import tempfile
import time
from contextlib import ExitStack
from pathlib import Path

import httpx
from local_services import (
    LOGS,
    ROOT,
    RUNTIME,
    clean_env,
    java_command,
    port,
    process,
    wait,
)


def main():
    jar = Path(
        os.environ.get("VERIFY_BACKEND_JAR", ROOT / "backend/target/backend-1.0.0.jar")
    ).resolve(strict=True)
    java_executable = java_command()
    LOGS.mkdir(exist_ok=True)
    db, redis, java, runtime, remote = (port() for _ in range(5))
    assert len({db, redis, java, runtime, remote}) == 5
    password, admin, token, agent_token = (secrets.token_hex(24) for _ in range(4))
    base = clean_env()
    with ExitStack() as stack:
        temp = Path(
            stack.enter_context(
                tempfile.TemporaryDirectory(dir=LOGS, prefix="integration-")
            )
        )
        compose = [
            "docker",
            "compose",
            "-p",
            "aegis-v2-test-" + secrets.token_hex(4),
            "-f",
            str(ROOT / "deploy/podman-compose.yml"),
        ]
        database = dict(
            base,
            DB_PORT=db,
            REDIS_PORT=redis,
            DB_PASSWORD=password,
            COMPOSE_DISABLE_ENV_FILE="1",
        )

        def docker(*args):
            subprocess.run([*compose, *args], check=True, env=database, cwd=temp)

        stack.callback(docker, "down", "--volumes")
        docker("up", "--pull", "never", "-d", "--wait", "--wait-timeout", "110")
        endpoint = "http://127.0.0.1:" + runtime
        java_url = "http://127.0.0.1:" + java
        address = "http://127.0.0.1:" + remote + "/mcp"
        roots = temp / "inspection"
        roots.mkdir()
        (roots / "evidence.txt").write_text("evidence")
        stack.enter_context(
            process(
                "verify-http",
                [
                    sys.executable,
                    str(ROOT / "mcp-servers/linux_server.py"),
                    "--http",
                    "--port",
                    remote,
                ],
                temp,
                dict(base, AEGIS_ALLOWED_ROOTS=str(roots), AEGIS_MCP_TOKEN=agent_token),
            )
        )
        mysql = {
            "AEGIS_MCP_MYSQL_" + k: v
            for k, v in {
                "HOST": "127.0.0.1",
                "PORT": db,
                "USER": "osagent",
                "PASSWORD": password,
            }.items()
        }
        config = temp / "servers.json"
        config.write_text(
            json.dumps(
                [
                    {
                        "id": "remote",
                        "nodeId": "node-b",
                        "name": "remote",
                        "enabled": True,
                        "transport": "http",
                        "url": address,
                        "tokenEnv": "AEGIS_MCP_NODE_B",
                        "read": ["disk_usage"],
                    },
                    {
                        "id": "metrics",
                        "nodeId": "local",
                        "name": "mysql",
                        "enabled": True,
                        "transport": "stdio",
                        "script": str(ROOT / "mcp-servers/monitoring_server.py"),
                        "envKeys": list(mysql),
                        "read": ["mysql_status"],
                    },
                ]
            )
        )
        python_env = dict(
            base,
            **mysql,
            AEGIS_MCP_NODE_B=agent_token,
            AGENT_RUNTIME_TOKEN=token,
            AEGIS_ALLOWED_ROOTS=str(roots),
            AEGIS_DATA_DIR=str(temp / "runtime"),
            AEGIS_SERVERS_FILE=str(config),
        )

        def start_runtime():
            proc = stack.enter_context(
                process(
                    "verify-runtime",
                    [
                        sys.executable,
                        "-m",
                        "uvicorn",
                        "aegis.api:app",
                        "--host",
                        "127.0.0.1",
                        "--port",
                        runtime,
                    ],
                    RUNTIME,
                    python_env,
                )
            )
            wait(proc, endpoint + "/health")
            return proc

        runtime_proc = start_runtime()
        backend = stack.enter_context(
            process(
                "verify-java",
                [java_executable, "-jar", str(jar)],
                temp,
                dict(
                    database,
                    AGENT_RUNTIME_URL=endpoint,
                    AGENT_RUNTIME_TOKEN=token,
                    SERVER_ADDRESS="127.0.0.1",
                    JWT_SECRET=secrets.token_hex(32),
                    EXECUTOR_SHARED_SECRET=secrets.token_hex(32),
                    BACKEND_PORT=java,
                    INITIAL_ADMIN_PASSWORD=admin,
                ),
            )
        )
        api = java_url + "/api/v1"
        wait(backend, api + "/actuator/health/readiness")
        client = stack.enter_context(
            httpx.Client(base_url=api + "/runtime/", trust_env=False, timeout=40)
        )
        assert client.get("catalog").status_code == 401
        login = client.post(
            api + "/auth/login", json={"username": "admin", "password": admin}
        )
        login.raise_for_status()
        client.headers["Authorization"] = "Bearer " + login.json()["data"]["token"]

        def request(method, path, body=None):
            response = client.request(method, path, json=body)
            if not response.is_success:
                raise AssertionError(
                    (method, path, response.status_code, response.text[:250])
                )
            return response.json()

        cat = request("GET", "catalog")
        servers = [(s["id"], s["status"], s.get("error")) for s in cat["servers"]]
        assert len(servers) == 4 and all(x[1] == "ONLINE" for x in servers), servers
        assert not cat["modelAvailable"]
        print("Login, gateway and discovery OK", servers, flush=True)

        def finish(url, status="SUCCEEDED"):
            for _ in range(180):
                run = request("GET", url)
                if run["status"] not in ("QUEUED", "RUNNING"):
                    assert run["status"] == status, (run["status"], run.get("error"))
                    return run
                time.sleep(0.3)
            raise TimeoutError(url)

        def execute(workflow, node="local"):
            run = request(
                "POST",
                "runs",
                {
                    "mode": "workflow",
                    "nodeId": node,
                    "workflowId": workflow,
                    "input": "integration",
                },
            )
            return "runs/" + run["id"]

        for node, server, tool in (
            ("node-b", "remote", "disk_usage"),
            ("local", "metrics", "mysql_status"),
        ):
            steps = [{"serverId": server, "tool": tool, "args": {}}]
            if node == "local":
                steps.insert(
                    0, {"serverId": "linux", "tool": "memory_usage", "args": {}}
                )
            request(
                "POST",
                "workflows",
                {"id": "smoke", "name": "Smoke", "nodeId": node, "steps": steps},
            )
            run = finish(execute("smoke", node))
            evidence = [e["data"] for e in run["events"] if e["kind"] == "tool_result"]
            assert (
                len(evidence) == len(steps)
                and evidence[-1]["tool"] == tool
                and evidence[-1]["result"]
            )
            request("DELETE", "workflows/smoke")
            print("Workflow OK", node, tool, flush=True)
        url = execute("disk-check")
        assert "evidence.txt" in finish(url)["answer"]
        stream = client.get(url + "/events?after=2")
        assert (
            "id: 3\n" in stream.text
            and "id: 2\n" not in stream.text
            and "tool_result" in stream.text
        )
        report = client.get(url + "/report")
        assert (
            "evidence.txt" in report.text
            and "text/markdown" in report.headers["content-type"]
        )
        print("Real disk, event replay and Markdown OK", flush=True)
        url = execute("save-report")
        approval = finish(url, "WAITING_APPROVAL")["approval"]
        runtime_proc.terminate()
        runtime_proc.wait(10)
        start_runtime()
        assert finish(url, "WAITING_APPROVAL")["approval"] == approval
        decision = {"approvalId": approval["id"], "decision": "approve"}
        request("POST", url + "/decision", decision)
        assert client.post(url + "/decision", json=decision).status_code == 409
        finish(url)
        assert len(list((temp / "runtime/reports").glob("*.json"))) == 1
        print("Runtime process restart and one approved snapshot OK", flush=True)
        if os.getenv("VERIFY_V2_UI") == "1":
            subprocess.run(
                ["node", "-e", (ROOT / "scripts/verify-v2-ui.cjs").read_text("utf-8")],
                env=dict(
                    base, TEST_PASSWORD=admin, TEST_BASE=java_url, TEST_PORT=port()
                ),
                cwd=ROOT / "frontend",
                check=True,
                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
            )

            print("Browser login, run and tool evidence OK", flush=True)
    print("Isolated integration resources released", flush=True)


if __name__ == "__main__":
    main()
