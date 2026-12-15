"""Run the V2 workbench on Windows or Linux, without a Linux maintenance executor."""

import argparse
import hashlib
import re
import secrets
import socket
import subprocess
import sys
import tempfile
import time
from contextlib import ExitStack
from pathlib import Path

import httpx
from local_services import LOGS, ROOT, RUNTIME, clean_env, java_command, process, wait


def read_values(path: Path, pattern):
    values = {}
    if path.exists():
        for line in path.read_text("utf-8-sig").splitlines():
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            key, sep, value = line.partition("=")
            if not sep or not re.fullmatch(pattern, key):
                raise ValueError(f"配置文件 {path.name} 中存在不支持的变量或格式")
            values[key] = value
    return values


def local_config(path):
    names = (
        "DB_PASSWORD",
        "INITIAL_ADMIN_PASSWORD",
        "JWT_SECRET",
        "EXECUTOR_SHARED_SECRET",
        "AGENT_RUNTIME_TOKEN",
    )
    if not path.exists():
        with path.open("x", encoding="utf-8") as out:
            for name in names:
                print(
                    name
                    + "="
                    + secrets.token_hex(24 if name == "INITIAL_ADMIN_PASSWORD" else 32),
                    file=out,
                )
    values = read_values(path, "|".join(names))
    if not all(values.get(name) for name in names):
        raise ValueError("本机开发配置不完整")
    return values


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--check", action="store_true", help="使用临时数据并在启动检查后退出"
    )
    check = parser.parse_args().check
    jar = ROOT / "backend/target/backend-1.0.0.jar"
    vite = ROOT / "frontend/node_modules/vite/bin/vite.js"
    if not jar.is_file():
        raise SystemExit("请先执行 mvn -pl backend package")
    if not vite.is_file():
        raise SystemExit("请先执行 pnpm --dir frontend install --frozen-lockfile")
    java = java_command()
    for number in (19090, 19100, 5173, 13306, 16379):
        with socket.socket() as sock:
            try:
                sock.bind(("127.0.0.1", number))
            except OSError as exc:
                raise SystemExit(f"端口 {number} 已占用，请检查是否已经启动。") from exc
    LOGS.mkdir(exist_ok=True)
    base = clean_env()
    with ExitStack() as stack:
        if check:
            folder = Path(
                stack.enter_context(
                    tempfile.TemporaryDirectory(dir=LOGS, prefix="startup-")
                )
            )
        else:
            folder = ROOT / "data/v2"
            folder.mkdir(parents=True, exist_ok=True)
        config = local_config(folder / "desktop.env")
        plugins = (
            {} if check else read_values(ROOT / ".env.runtime", "AEGIS_[A-Z0-9_]+")
        )
        project = (
            "aegis-v2-check-" + secrets.token_hex(4)
            if check
            else "aegis-v2-"
            + hashlib.sha256(str(folder.resolve()).encode()).hexdigest()[:10]
        )
        database = dict(
            base,
            DB_PORT="13306",
            REDIS_PORT="16379",
            DB_PASSWORD=config["DB_PASSWORD"],
            COMPOSE_DISABLE_ENV_FILE="1",
        )

        def compose(*args):
            subprocess.run(
                [
                    "docker",
                    "compose",
                    "-p",
                    project,
                    "-f",
                    str(ROOT / "deploy/podman-compose.yml"),
                    *args,
                ],
                env=database,
                cwd=folder,
                check=True,
            )

        stack.callback(compose, "down", *(["--volumes"] if check else []))
        compose("up", "-d", "--wait", "--wait-timeout", "120")
        endpoint = "http://127.0.0.1:19100"
        api = "http://127.0.0.1:19090/api/v1"
        ui = "http://127.0.0.1:5173/runtime"
        runtime_env = {
            **base,
            "AEGIS_DATA_DIR": str(folder / "runtime"),
            **plugins,
            "AGENT_RUNTIME_TOKEN": config["AGENT_RUNTIME_TOKEN"],
        }
        backend_env = {
            **database,
            **config,
            "SERVER_ADDRESS": "127.0.0.1",
            "BACKEND_PORT": "19090",
            "AGENT_RUNTIME_URL": endpoint,
            "EXECUTOR_BASE_URL": "http://127.0.0.1:1",
        }
        runtime = stack.enter_context(
            process(
                "desktop-runtime",
                [
                    sys.executable,
                    "-m",
                    "uvicorn",
                    "aegis.api:app",
                    "--host",
                    "127.0.0.1",
                    "--port",
                    "19100",
                    "--workers",
                    "1",
                ],
                RUNTIME,
                runtime_env,
            )
        )
        backend = stack.enter_context(
            process("desktop-backend", [java, "-jar", str(jar)], folder, backend_env)
        )
        wait(runtime, endpoint + "/health")
        wait(backend, api + "/actuator/health/readiness")
        frontend = stack.enter_context(
            process(
                "desktop-vite",
                [
                    "node",
                    str(vite),
                    "--host",
                    "127.0.0.1",
                    "--port",
                    "5173",
                    "--strictPort",
                ],
                ROOT / "frontend",
                base,
            )
        )
        wait(frontend, ui)
        if check:
            with httpx.Client(
                base_url="http://127.0.0.1:5173/api/v1/", trust_env=False, timeout=15
            ) as client:
                login = client.post(
                    "auth/login",
                    json={
                        "username": "admin",
                        "password": config["INITIAL_ADMIN_PASSWORD"],
                    },
                )
                login.raise_for_status()
                client.headers["Authorization"] = (
                    "Bearer " + login.json()["data"]["token"]
                )
                catalog = client.get("runtime/catalog")
                catalog.raise_for_status()
                if not all(
                    server["status"] == "ONLINE" for server in catalog.json()["servers"]
                ):
                    raise RuntimeError("本机插件未就绪")
                print("Vite、JWT 登录、后端代理、运行时和本机 MCP 插件就绪。")
            return
        print(
            f"智能巡检工作台  {ui}\n账号 admin，首次密码见 {folder / 'desktop.env'} 的 INITIAL_ADMIN_PASSWORD。"
        )
        print("按 Ctrl+C 停止。保留本机数据和数据库卷。")
        try:
            while all(p.poll() is None for p in (runtime, backend, frontend)):
                time.sleep(1)
            raise RuntimeError("服务退出，请检查 logs/desktop-*.log")
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
