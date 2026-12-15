"""Common helpers for isolated integration checks and local development."""

import os
import socket
import subprocess
import time
from contextlib import contextmanager
from pathlib import Path

import httpx

ROOT = Path(__file__).resolve().parents[1]
RUNTIME = ROOT / "agent-runtime"
LOGS = ROOT / "logs"


def port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return str(sock.getsockname()[1])


def wait(server, url):
    # A cold MySQL volume applies all Flyway migrations before the first user can log in.
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline:
        if server.poll() is not None:
            break
        try:
            if httpx.get(url, trust_env=False, timeout=2).is_success:
                return
        except httpx.HTTPError:
            pass
        time.sleep(0.8)
    raise RuntimeError("Service not ready: " + url)


@contextmanager
def process(name, command, cwd, env):
    with open(LOGS / f"{name}.log", "wb") as log:
        proc = subprocess.Popen(
            command,
            cwd=cwd,
            env=env,
            stdout=log,
            stderr=subprocess.STDOUT,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        try:
            yield proc
        finally:
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(8)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait()


def java_command():
    # The Windows Oracle javapath launcher starts a child JVM and cannot stop it on terminate().
    jdk = os.environ.get("JAVA_HOME")
    java_executable = (
        str(Path(jdk) / "bin" / ("java.exe" if os.name == "nt" else "java"))
        if jdk
        else "java"
    )
    if os.name == "nt" and not jdk:
        raise RuntimeError(
            "Set JAVA_HOME to the JDK directory for Windows integration tests"
        )
    return java_executable


def clean_env():
    base = {
        k: v
        for k, v in os.environ.items()
        if not k.upper().startswith(
            (
                "DB_",
                "JWT_",
                "AEGIS_",
                "AGENT_",
                "REDIS_",
                "SPRING_",
                "INITIAL_",
                "EXECUTOR_",
                "COMPOSE_",
                "LLM_",
                "OPENAI_",
                "MINIO_",
            )
        )
    }
    base.update(PYTHONUTF8="1", PYTHONDONTWRITEBYTECODE="1")
    return base
