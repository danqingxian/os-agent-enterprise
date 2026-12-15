"""Opt-in integrations. Each configured data source enables one read-only MCP tool."""

import json
import math
import os
import re
import ssl
from typing import Any

import httpx
from mcp.server.fastmcp import FastMCP
from mcp.types import ToolAnnotations

READ_ONLY = ToolAnnotations(readOnlyHint=True, destructiveHint=False)
LOOPBACK = {"127.0.0.1", "localhost", "::1"}
MAX_BYTES = 1_048_576


def _get(source: str, suffix: str = "", *, params: dict | None = None) -> str:
    """Only the operator's URL, path suffix and credentials can reach the network."""
    prefix = f"AEGIS_MCP_{source}"
    endpoint = httpx.URL(os.environ[prefix + "_URL"])
    if (
        not endpoint.host
        or endpoint.userinfo
        or endpoint.query
        or endpoint.fragment
        or not (endpoint.scheme == "https" or (endpoint.scheme == "http" and endpoint.host in LOOPBACK))
    ):
        raise ValueError(
            "Configure HTTPS or loopback HTTP without embedded credentials or query strings"
        )
    url = str(endpoint).rstrip("/") + suffix if suffix else str(endpoint)
    token = os.getenv(prefix + "_TOKEN")
    headers = {"Authorization": f"Bearer {token}"} if token else {}
    with (
        httpx.Client(timeout=4, follow_redirects=False, trust_env=False) as client,
        client.stream("GET", url, headers=headers, params=params) as response,
    ):
        response.raise_for_status()
        body = bytearray()
        for chunk in response.iter_bytes():
            if len(body) + len(chunk) > MAX_BYTES:
                raise ValueError("Monitoring response exceeds the size limit")
            body.extend(chunk)
    return body.decode("utf-8")


def nginx_status() -> dict[str, Any]:
    """读取运维方指定的 Nginx stub_status，返回连接数和累计请求数。"""
    match = re.fullmatch(
        r"\s*Active connections:\s*(\d+)\s+server\s+accepts\s+handled\s+requests\s+"
        r"(\d+)\s+(\d+)\s+(\d+)\s+Reading:\s*(\d+)\s+Writing:\s*(\d+)\s+Waiting:\s*(\d+)\s*",
        _get("NGINX_STATUS"),
    )
    if not match:
        raise ValueError("Invalid Nginx stub_status response")
    fields = ("active", "accepts", "handled", "requests", "reading", "writing", "waiting")
    return dict(zip(fields, map(int, match.groups()), strict=True))


def prometheus_targets() -> dict[str, Any]:
    """执行固定的 PromQL up 即时查询，按采集目标统计在线和离线数量，最多返回 100 条明细。"""
    result = json.loads(_get("PROMETHEUS", "/api/v1/query", params={"query": "up"}))
    if result.get("status") != "success" or result["data"].get("resultType") != "vector":
        raise ValueError("Invalid Prometheus response")
    samples = result["data"]["result"]
    targets = []
    online = 0
    for sample in samples:
        timestamp, value = sample["value"]
        if value not in ("0", "1") or not math.isfinite(float(timestamp)):
            raise ValueError("Invalid up sample")
        online += int(value)
        if len(targets) < 100:
            labels = sample["metric"]
            targets.append(
                {
                    "job": str(labels.get("job", ""))[:256],
                    "instance": str(labels.get("instance", ""))[:256],
                    "up": value == "1",
                    "timestamp": float(timestamp),
                }
            )
    return {
        "total": len(samples),
        "up": online,
        "down": len(samples) - online,
        "targets": targets,
        "truncated": len(targets) < len(samples),
    }


def docker_info() -> dict[str, Any]:
    """从受限的 Docker Engine 只读代理获取容器与镜像数量。仅访问 GET /info。"""
    result = json.loads(_get("DOCKER", "/info"))
    fields = {
        "containers": "Containers",
        "running": "ContainersRunning",
        "paused": "ContainersPaused",
        "stopped": "ContainersStopped",
        "images": "Images",
    }
    if any(type(result.get(key)) is not int or result[key] < 0 for key in fields.values()):
        raise ValueError("Invalid Docker info response")
    return {name: result[key] for name, key in fields.items()}


def mysql_status() -> dict[str, Any]:
    """使用运维方配置的只读账号查看 MySQL 连接、运行时间和慢查询计数。"""
    import pymysql

    host = os.environ["AEGIS_MCP_MYSQL_HOST"]
    fields = {
        "Uptime": "uptimeSeconds",
        "Threads_connected": "threadsConnected",
        "Threads_running": "threadsRunning",
        "Slow_queries": "slowQueries",
        "Aborted_connects": "abortedConnects",
    }
    context = None
    if host not in LOOPBACK or os.getenv("AEGIS_MCP_MYSQL_CA"):
        context = ssl.create_default_context(cafile=os.getenv("AEGIS_MCP_MYSQL_CA") or None)
    with (
        pymysql.connect(
            host=host,
            port=int(os.getenv("AEGIS_MCP_MYSQL_PORT", "3306")),
            user=os.environ["AEGIS_MCP_MYSQL_USER"],
            password=os.environ["AEGIS_MCP_MYSQL_PASSWORD"],
            ssl=context,
            connect_timeout=4,
            read_timeout=4,
            write_timeout=4,
            local_infile=False,
        ) as connection,
        connection.cursor() as cursor,
    ):
        cursor.execute(
            "SHOW GLOBAL STATUS WHERE Variable_name IN "
            "('Uptime','Threads_connected','Threads_running','Slow_queries','Aborted_connects')"
        )
        rows = dict(cursor.fetchall())
    if not fields.keys() <= rows.keys():
        raise ValueError("Incomplete MySQL status response")
    return {name: int(rows[key]) for key, name in fields.items()}


def build_server() -> FastMCP:
    app = FastMCP("AegisOS monitoring", log_level="WARNING")
    sources = {
        "AEGIS_MCP_NGINX_STATUS_URL": nginx_status,
        "AEGIS_MCP_PROMETHEUS_URL": prometheus_targets,
        "AEGIS_MCP_DOCKER_URL": docker_info,
        "AEGIS_MCP_MYSQL_HOST": mysql_status,
    }
    for variable, handler in sources.items():
        if os.getenv(variable):
            app.tool(annotations=READ_ONLY)(handler)
    return app


if __name__ == "__main__":
    build_server().run(transport="stdio")
