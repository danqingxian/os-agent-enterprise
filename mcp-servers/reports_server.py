"""A private stdio MCP server. Only the approval-aware runtime should launch it."""

import hashlib
import json
import os
import stat
import tempfile
from pathlib import Path
from typing import Annotated, Any

from mcp.server.fastmcp import FastMCP
from mcp.types import ToolAnnotations
from pydantic import Field

server = FastMCP("AegisOS reports", log_level="WARNING")
MAX_SNAPSHOT_BYTES = 1_048_576
RunId = Annotated[str, Field(pattern=r"^[A-Za-z0-9_-]{1,128}$")]


def _report_dir() -> Path:
    base = Path(os.getenv("AEGIS_REPORT_DIR", ""))
    if not base.is_absolute():
        raise ValueError("AEGIS_REPORT_DIR must be an absolute directory")
    base.mkdir(parents=True, exist_ok=True, mode=0o700)
    return base.resolve(strict=True)


@server.tool(
    annotations=ToolAnnotations(
        readOnlyHint=False, destructiveHint=False, idempotentHint=True, openWorldHint=False
    )
)
def save_snapshot(run_id: RunId, snapshot: dict[str, Any]) -> dict[str, Any]:
    """保存已审批的巡检证据。相同任务与内容仅写入一次，内容冲突时拒绝覆盖。"""
    body = (
        json.dumps(
            {"runId": run_id, "snapshot": snapshot},
            sort_keys=True,
            separators=(",", ":"),
            ensure_ascii=False,
            allow_nan=False,
        ).encode("utf-8")
        + b"\n"
    )
    if len(body) > MAX_SNAPSHOT_BYTES:
        raise ValueError("Snapshot exceeds the size limit")

    # A caller can supply an opaque run ID, never a destination name or directory.
    snapshot_id = hashlib.sha256(run_id.encode("utf-8")).hexdigest()
    base = _report_dir()
    target = base / f"{snapshot_id}.json"
    created = False
    # Linking a complete, fsynced file publishes it atomically without replacing
    # an earlier writer, even when two independent stdio processes race.
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(dir=base, prefix=".pending-", delete=False) as stream:
            temporary = Path(stream.name)
            stream.write(body)
            stream.flush()
            os.fsync(stream.fileno())
        try:
            os.link(temporary, target)
            created = True
        except FileExistsError:
            info = target.lstat()
            if (
                not stat.S_ISREG(info.st_mode)
                or info.st_size != len(body)
                or target.read_bytes() != body
            ):
                raise ValueError("A different snapshot already exists for this run") from None
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)
    return {
        "snapshotId": snapshot_id,
        "sha256": hashlib.sha256(body).hexdigest(),
        "bytes": len(body),
        "created": created,
    }


if __name__ == "__main__":
    server.run(transport="stdio")
