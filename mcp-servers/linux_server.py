"""Local OS inspection via MCP stdio, or an authenticated loopback HTTP endpoint."""

import argparse
import heapq
import hmac
import os
import platform
import re
import shutil
import stat
import subprocess
import time
from pathlib import Path
from typing import Annotated, Any

import psutil
from mcp.server.fastmcp import FastMCP
from mcp.types import ToolAnnotations
from pydantic import Field

server = FastMCP("AegisOS inspection", stateless_http=True, json_response=True, log_level="WARNING")
READ_ONLY = ToolAnnotations(readOnlyHint=True, destructiveHint=False, openWorldHint=False)
Limit = Annotated[int, Field(ge=1, le=100, strict=True)]
MAX_ENTRIES = 20_000
MAX_DEPTH = 12


def _is_link(info: os.stat_result) -> bool:
    # Windows junctions can redirect traversal even when is_symlink() is false.
    return stat.S_ISLNK(info.st_mode) or bool(
        getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT
    )


def _roots() -> list[Path]:
    configured = [Path(item) for item in os.getenv("AEGIS_ALLOWED_ROOTS", "").split(os.pathsep) if item]
    if not configured or any(not p.is_absolute() for p in configured):
        raise ValueError("AEGIS_ALLOWED_ROOTS must contain absolute directories")
    roots = [p.resolve(strict=True) for p in configured]
    if not all(p.is_dir() for p in roots):
        raise ValueError("Invalid inspection root")
    return roots


def _directory(path: str) -> Path:
    roots = _roots()
    target = Path(path) if path else roots[0]
    if not target.is_absolute() or ".." in target.parts:
        raise ValueError("Path must be an absolute directory under a configured root")
    for root in roots:
        if not target.is_relative_to(root):
            continue
        current = root
        for part in target.relative_to(root).parts:
            current /= part
            if _is_link(current.lstat()):
                raise ValueError("Symlinks and junctions cannot be inspected")
        resolved = current.resolve(strict=True)
        if resolved.is_relative_to(root) and resolved.is_dir():
            return resolved
    raise ValueError("Directory is outside the allowed roots")


@server.tool(annotations=READ_ONLY)
def disk_usage(path: str = "") -> dict[str, Any]:
    """查询指定目录所在分区的总容量、已用和剩余字节数。留空使用第一个授权目录。"""
    directory = _directory(path)
    usage = shutil.disk_usage(directory)
    mount = next((p for p in (directory, *directory.parents) if os.path.ismount(p)), None)
    return {
        "path": str(directory),
        "mountPoint": str(mount) if mount else None,
        "totalBytes": usage.total,
        "usedBytes": usage.used,
        "freeBytes": usage.free,
        "usedPercent": round(usage.used * 100 / usage.total, 2) if usage.total else None,
    }


@server.tool(annotations=READ_ONLY)
def find_large_files(
    path: str = "", limit: Limit = 10, min_bytes: Annotated[int, Field(ge=0, strict=True)] = 0
) -> dict[str, Any]:
    """在授权目录内按文件大小降序列出路径和字节数。只读元数据，跳过链接和其他文件系统。"""
    directory = _directory(path)
    device = directory.stat().st_dev
    deadline = time.monotonic() + 5
    pending = [(directory, 0)]
    largest: list[tuple[int, str]] = []
    scanned = skipped = visited = 0
    truncated = False
    while pending:
        parent, depth = pending.pop()
        try:
            if _is_link(parent.lstat()) or not parent.resolve(strict=True).is_relative_to(directory):
                skipped += 1
                continue
            with os.scandir(parent) as entries:
                for entry in entries:
                    if visited >= MAX_ENTRIES or time.monotonic() >= deadline:
                        truncated = True
                        pending.clear()
                        break
                    visited += 1
                    try:
                        info = entry.stat(follow_symlinks=False)
                    except OSError:
                        skipped += 1
                        continue
                    # Windows DirEntry.stat() leaves st_dev at zero. Volume mount
                    # points on Windows are reparse points and are filtered above.
                    if _is_link(info) or (os.name != "nt" and info.st_dev != device):
                        skipped += 1
                    elif stat.S_ISDIR(info.st_mode):
                        if depth >= MAX_DEPTH:
                            truncated = True
                        else:
                            pending.append((Path(entry.path), depth + 1))
                    elif stat.S_ISREG(info.st_mode):
                        scanned += 1
                        if info.st_size >= min_bytes:
                            item = (info.st_size, entry.path)
                            if len(largest) < limit:
                                heapq.heappush(largest, item)
                            else:
                                heapq.heappushpop(largest, item)
        except OSError:
            if parent == directory:
                raise
            skipped += 1
    return {
        "path": str(directory),
        "files": [{"path": name, "sizeBytes": size} for size, name in sorted(largest, reverse=True)],
        "scannedFiles": scanned,
        "skipped": skipped,
        "truncated": truncated,
    }


@server.tool(annotations=READ_ONLY)
def process_list(limit: Limit = 10) -> dict[str, Any]:
    """按常驻内存排序列出进程 PID、名称和字节数，不返回命令行或环境变量。"""
    rows = []
    skipped = 0
    for proc in psutil.process_iter(["pid", "name", "memory_info"]):
        info = proc.info
        if info["memory_info"] is None or info["name"] is None:
            skipped += 1
            continue
        rows.append({"pid": info["pid"], "name": info["name"], "rssBytes": info["memory_info"].rss})
    return {
        "processes": heapq.nlargest(limit, rows, key=lambda row: row["rssBytes"]),
        "skipped": skipped,
    }


@server.tool(annotations=READ_ONLY)
def memory_usage() -> dict[str, Any]:
    """查询物理内存的总量、可用量、已用量和使用率。"""
    mem = psutil.virtual_memory()
    return {
        "totalBytes": mem.total,
        "availableBytes": mem.available,
        "usedBytes": mem.total - mem.available,
        "usedPercent": mem.percent,
    }


ServiceName = Annotated[str, Field(pattern=r"^[A-Za-z0-9_][A-Za-z0-9_.@-]{0,127}$")]


@server.tool(annotations=READ_ONLY)
def service_status(name: ServiceName) -> dict[str, Any]:
    """查询给定服务名的当前状态，支持 Linux systemd 和 Windows 服务。"""
    if not re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.@-]{0,127}", name):
        raise ValueError("Invalid service name")
    if platform.system() == "Windows":
        return {"name": name, "status": psutil.win_service_get(name).status()}
    if platform.system() != "Linux":
        raise RuntimeError("Service status requires systemd or Windows")
    unit = name if name.endswith(".service") else name + ".service"
    systemctl = next((p for p in ("/usr/bin/systemctl", "/bin/systemctl") if os.path.isfile(p)), None)
    if not systemctl:
        raise RuntimeError("systemctl is unavailable")
    result = subprocess.run(
        [systemctl, "show", "--property=LoadState,ActiveState", "--", unit],
        capture_output=True,
        text=True,
        timeout=3,
        env={"LANG": "C"},
        check=False,
    )
    fields = dict(line.split("=", 1) for line in result.stdout.splitlines() if "=" in line)
    if result.returncode or fields.get("LoadState") == "not-found" or not fields.get("ActiveState"):
        raise RuntimeError("Service not found or systemd unavailable")
    return {"name": unit, "status": fields["ActiveState"]}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--http", action="store_true", help="Serve Streamable HTTP on loopback at /mcp")
    parser.add_argument("--port", type=int, default=19101)
    args = parser.parse_args()
    _roots()
    if not args.http:
        server.run(transport="stdio")
        return
    import uvicorn
    from starlette.datastructures import Headers
    from starlette.responses import Response

    token = os.environ.get("AEGIS_MCP_TOKEN", "")
    if not token.strip() or not token.isascii() or any(c.isspace() for c in token):
        parser.error("Set AEGIS_MCP_TOKEN to a non-empty ASCII bearer token")
    app = server.streamable_http_app()

    async def authenticated(scope, receive, send):
        if scope["type"] == "http":
            value = Headers(scope=scope).get("authorization", "")
            if not hmac.compare_digest(value.encode(), f"Bearer {token}".encode()):
                await Response(status_code=401, headers={"WWW-Authenticate": "Bearer"})(
                    scope, receive, send
                )
                return
        await app(scope, receive, send)

    uvicorn.run(authenticated, host="127.0.0.1", port=args.port, access_log=False, log_level="warning")


if __name__ == "__main__":
    main()
