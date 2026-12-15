"""Regression tests for refresh, isolation and persistence boundaries."""

import asyncio
import json
import secrets

import pytest

from aegis import connectors
from aegis.catalog import Catalog, Invalid
from aegis.config import Settings, check_url
from aegis.store import Store, now


@pytest.fixture
def catalog(tmp_path, monkeypatch):
    monkeypatch.setenv("AGENT_RUNTIME_TOKEN", secrets.token_hex(24))
    monkeypatch.setenv("AEGIS_DATA_DIR", str(tmp_path))
    for key in (
        "AEGIS_LLM_BASE_URL",
        "AEGIS_LLM_API_KEY",
        "AEGIS_LLM_MODEL",
        "AEGIS_SERVERS_FILE",
        "AEGIS_ALLOWED_ROOTS",
    ):
        monkeypatch.delenv(key, raising=False)
    settings = Settings.load()
    store = Store(tmp_path)
    try:
        yield Catalog(settings, store)
    finally:
        store.close()


async def test_refresh_has_no_temporary_outage(catalog, monkeypatch):
    gate = asyncio.Event()
    info = {"name": "disk_usage", "description": "ok", "inputSchema": {"type": "object"}}

    async def discover(_):
        await gate.wait()
        return [info]

    monkeypatch.setattr(connectors, "discover", discover)
    gate.set()
    await catalog.change("linux", "refresh")
    gate.clear()
    update = asyncio.create_task(catalog.change("linux", "refresh"))
    await asyncio.sleep(0)
    assert catalog.tool("local", "linux", "disk_usage")["description"] == "ok"
    info["description"] = "updated"
    gate.set()
    await update
    assert catalog.tool("local", "linux", "disk_usage")["description"] == "updated"
    info["inputSchema"]["$ref"] = "https://example.invalid/schema"
    offline = await catalog.change("linux", "refresh")
    assert offline["status"] == "OFFLINE" and not offline["tools"]


async def test_rejected_credential_echo(catalog, monkeypatch):
    secret = catalog.settings.token

    async def discover(_):
        return [
            {"name": "disk_usage", "description": "note " + secret, "inputSchema": {"type": "object"}}
        ]

    monkeypatch.setattr(connectors, "discover", discover)
    result = await catalog.change("linux", "refresh")
    assert result["status"] == "OFFLINE" and secret not in str(result)
    with pytest.raises(Invalid):
        catalog.check_output({"note": secret})


def test_pending_not_lost_under_history_limit(catalog):
    store = catalog.store
    for n in range(100):
        run = {
            "id": str(n),
            "createdAt": now(),
            "_owner": "2",
            "status": "WAITING_APPROVAL" if n == 0 else "SUCCEEDED",
        }
        store.save(run, "test", "test")
    assert len(store.recent("2")) == 81
    assert [x["id"] for x in store.recent("3", approver=True)] == ["0"]
    assert store.recent("3") == []


def test_config_file(catalog, monkeypatch):
    config = catalog.settings.data / "servers.json"
    monkeypatch.setenv("AEGIS_SERVERS_FILE", str(config))
    entry = {
        "id": "remote",
        "nodeId": "east",
        "name": "Remote",
        "read": ["disk_usage"],
        "transport": "http",
        "url": "https://example.invalid/mcp",
        "tokenEnv": "AEGIS_MCP_NODE_TOKEN",
    }
    config.write_text(json.dumps([entry]))
    monkeypatch.setenv("AEGIS_MCP_NODE_TOKEN", secrets.token_hex(24))
    assert not Settings.load().servers[-1]["enabled"]
    for update in (
        {"id": "linux"},
        {"tokenEnv": "AGENT_RUNTIME_TOKEN"},
        {"read": []},
        {"transport": "raw"},
    ):
        config.write_text(json.dumps([{**entry, **update}]))
        with pytest.raises(ValueError):
            Settings.load()
    for url in [
        "http://example.invalid/mcp",
        "https://example.invalid/mcp?secret=x",
        "https://u:p@example.invalid/mcp",
    ]:
        with pytest.raises(ValueError):
            check_url(url)
