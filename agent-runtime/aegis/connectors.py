"""MCP transports for deployment-owned server configurations."""

import asyncio
import json
import math
import os
from contextlib import AsyncExitStack, asynccontextmanager
from pathlib import Path
from typing import Any

import httpx
from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client
from mcp.client.streamable_http import streamable_http_client

MAX_TOOLS = 256
MAX_PAYLOAD = 1_048_576


class ConnectorError(RuntimeError):
    """Public diagnostic. Never pass raw exceptions, remote bodies or tokens to the UI."""


def _cause(exc: BaseException) -> BaseException:
    # AnyIO transport and session context managers can nest the same error.
    while isinstance(exc, BaseExceptionGroup):
        exc = exc.exceptions[0]
    return exc


@asynccontextmanager
async def _session(config: dict):
    timeout = float(config.get("timeout", 15))
    if not math.isfinite(timeout) or timeout <= 0:
        raise ConnectorError("MCP 超时必须为正数")
    try:
        async with asyncio.timeout(timeout), AsyncExitStack() as stack:
            if config["transport"] == "stdio":
                if not Path(config["command"]).is_absolute():
                    raise ConnectorError("MCP 启动程序必须使用绝对路径")
                # SDK inherits a small platform allowlist. Never pass os.environ
                # or HTTP authorization to an arbitrary subprocess.
                params = StdioServerParameters(
                    command=config["command"],
                    args=config.get("args", []),
                    env={"PYTHONUTF8": "1", **config.get("env", {})},
                )
                # The SDK requires a real file descriptor, and the stack owns its lifetime.
                errlog = stack.enter_context(open(os.devnull, "w"))  # noqa: ASYNC230, SIM115
                reader, writer = await stack.enter_async_context(stdio_client(params, errlog=errlog))
            elif config["transport"] == "http":
                url = httpx.URL(config["url"])
                if url.scheme not in {"http", "https"} or not url.host or url.userinfo or url.fragment:
                    raise ConnectorError("MCP HTTP 地址无效")
                token = config.get("token")
                headers = {"Authorization": f"Bearer {token}"} if token else {}
                http = await stack.enter_async_context(
                    httpx.AsyncClient(headers=headers, timeout=timeout, trust_env=False)
                )
                reader, writer, _ = await stack.enter_async_context(
                    streamable_http_client(str(url), http_client=http)
                )
            else:
                raise ConnectorError("不支持的 MCP 传输类型")
            client = await stack.enter_async_context(ClientSession(reader, writer))
            await client.initialize()
            yield client
    except Exception as exc:  # noqa: BLE001 - sanitize all third-party transport failures
        cause = _cause(exc)
        if isinstance(cause, ConnectorError):
            raise cause from None
        if isinstance(cause, (TimeoutError, httpx.TimeoutException)):
            raise ConnectorError("MCP 调用超时，操作结果未知") from None
        if isinstance(cause, httpx.HTTPStatusError):
            raise ConnectorError(f"MCP HTTP 请求失败（{cause.response.status_code}）") from None
        if isinstance(cause, FileNotFoundError):
            raise ConnectorError("找不到 MCP 启动程序") from None
        raise ConnectorError("MCP 连接或协议交互失败，请检查服务状态和配置") from None


def _bounded(value: Any) -> None:
    if len(json.dumps(value, ensure_ascii=False, allow_nan=False).encode("utf-8")) > MAX_PAYLOAD:
        raise ConnectorError("MCP 返回的数据过大")


async def discover(config: dict) -> list[dict]:
    """Read all tools/list pages in a single session. Never trust remote risk annotations."""
    tools = []
    names = set()
    cursors = set()
    cursor = None
    async with _session(config) as client:
        while True:
            page = await client.list_tools(cursor=cursor)
            for tool in page.tools:
                if tool.name in names or len(names) >= MAX_TOOLS:
                    raise ConnectorError("MCP 工具名称重复或数量超过上限")
                names.add(tool.name)
                tools.append(
                    {
                        "name": tool.name,
                        "description": tool.description or "",
                        "inputSchema": tool.inputSchema,
                    }
                )
            _bounded(tools)
            cursor = page.nextCursor
            if cursor is None:
                return tools
            if cursor in cursors or len(cursors) >= MAX_TOOLS:
                raise ConnectorError("MCP 工具列表分页异常")
            cursors.add(cursor)


async def invoke(config: dict, name: str, args: dict) -> dict:
    """Call exactly once. A timed-out write may have completed and must not be replayed."""
    async with _session(config) as client:
        result = await client.call_tool(name, arguments=args)
        if result.isError:
            message = " ".join(part.text for part in result.content if part.type == "text").lower()
            # Translate known local failures without exposing a plugin's raw stderr or credentials.
            if (
                "permission denied" in message
                or "access is denied" in message
                or "accessdenied" in message
            ):
                raise ConnectorError("MCP 工具权限不足")
            if "allowed roots" in message or "symlinks" in message or "configured root" in message:
                raise ConnectorError("巡检路径未授权或包含链接")
            if "different snapshot" in message:
                raise ConnectorError("同一任务已有内容不同的快照")
            if "validation error" in message:
                raise ConnectorError("MCP 工具参数校验失败")
            raise ConnectorError("MCP 工具执行失败，请检查参数、访问权限和目标是否可用")
        data = result.structuredContent
        if data is None:
            text = "\n".join(part.text for part in result.content if part.type == "text")
            if not text.strip():
                raise ConnectorError("MCP 工具未返回结构化数据或文本")
            try:
                parsed = json.loads(text)
            except json.JSONDecodeError:
                parsed = text
            data = parsed if isinstance(parsed, dict) else {"text": text}
        _bounded(data)
        return data
