"""Server addresses and permissions belong to the deployment, never to the LLM."""

import json
import os
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[2]
ID = r"^[a-z][a-z0-9_-]{0,47}$"
LINUX_READS = ["disk_usage", "find_large_files", "process_list", "memory_usage", "service_status"]


def check_url(value: str) -> str:
    parts = urlsplit(value)
    if (
        not parts.hostname
        or parts.username
        or parts.password
        or parts.fragment
        or parts.query
        or not (
            parts.scheme == "https"
            or (parts.scheme == "http" and parts.hostname in {"127.0.0.1", "localhost", "::1"})
        )
    ):
        raise ValueError("服务地址仅支持 HTTPS 或回环 HTTP，不接受 URL 中的凭据或查询参数")
    return value.rstrip("/")


@dataclass
class Settings:
    data: Path
    token: str = field(repr=False)
    servers: list[dict] = field(default_factory=list, repr=False)
    base_url: str = ""
    model: str = ""
    api_key: str = field(default="", repr=False)
    max_turns: int = 8
    max_tokens: int = 16000
    max_steps: int = 16
    timeout: float = 150
    approval_ttl: float = 900
    concurrency: int = 4

    @property
    def model_available(self):
        return bool(self.model and self.base_url and self.api_key)

    @classmethod
    def load(cls):
        data = Path(os.environ.get("AEGIS_DATA_DIR", ROOT / "agent-runtime" / "data")).resolve()
        token = os.environ.get("AGENT_RUNTIME_TOKEN", "")
        if (
            len(token) < 32
            or not token.isascii()
            or not token.isprintable()
            or any(c.isspace() for c in token)
        ):
            raise ValueError("AGENT_RUNTIME_TOKEN 需要至少 32 个非空白 ASCII 字符")
        settings = cls(
            data=data,
            token=token,
            model=os.getenv("AEGIS_LLM_MODEL", ""),
            api_key=os.getenv("AEGIS_LLM_API_KEY", ""),
            base_url=os.getenv("AEGIS_LLM_BASE_URL", ""),
        )
        if settings.base_url:
            settings.base_url = check_url(settings.base_url)
        scan = data / "inspection"
        scan.mkdir(mode=0o700, parents=True, exist_ok=True)
        servers = ROOT / "mcp-servers"
        settings.servers = [
            {
                "id": "linux",
                "name": "本机系统巡检",
                "nodeId": "local",
                "transport": "stdio",
                "command": sys.executable,
                "args": [str(servers / "linux_server.py")],
                "env": {"AEGIS_ALLOWED_ROOTS": os.environ.get("AEGIS_ALLOWED_ROOTS", str(scan))},
                "read": LINUX_READS,
                "enabled": True,
                "timeout": 20,
            },
            {
                "id": "reports",
                "name": "巡检快照",
                "nodeId": "local",
                "transport": "stdio",
                "command": sys.executable,
                "args": [str(servers / "reports_server.py")],
                "env": {"AEGIS_REPORT_DIR": str(data / "reports")},
                "read": [],
                "enabled": True,
                "timeout": 20,
            },
        ]
        path = os.getenv("AEGIS_SERVERS_FILE")
        if path:
            declared = json.loads(Path(path).read_text("utf-8-sig"))
            if not isinstance(declared, list):
                raise ValueError("插件清单必须是数组")
            for entry in declared:
                if not all(
                    isinstance(entry.get(k), str) and re.fullmatch(ID, entry[k])
                    for k in ("id", "nodeId")
                ):
                    raise ValueError("插件或节点标识无效")
                if entry["id"] in {s["id"] for s in settings.servers}:
                    raise ValueError("插件标识重复")
                allowed = entry.get("read")
                if (
                    not isinstance(allowed, list)
                    or not allowed
                    or not all(isinstance(s, str) for s in allowed)
                ):
                    raise ValueError("需明确列出允许调用的只读工具")
                plugin = {k: entry[k] for k in ("id", "nodeId", "name", "read", "transport")}
                plugin.update(enabled=entry.get("enabled") is True, timeout=20)
                if plugin["transport"] == "http":
                    plugin["url"] = check_url(entry["url"])
                    if entry.get("tokenEnv"):
                        key = entry["tokenEnv"]
                        if not re.fullmatch("AEGIS_MCP_[A-Z0-9_]+", key) or not os.getenv(key):
                            raise ValueError("缺少 AEGIS_MCP_* 插件令牌")
                        plugin["token"] = os.environ[key]
                elif plugin["transport"] == "stdio":
                    # Only an operator-managed script path is accepted, never browser-provided commands.
                    program = Path(entry["script"]).resolve(strict=True)
                    if not program.is_file() or program.suffix != ".py":
                        raise ValueError("请指定受信的 Python 插件")
                    keys = entry.get("envKeys", [])
                    if not all(re.fullmatch("AEGIS_MCP_[A-Z0-9_]+", k) for k in keys):
                        raise ValueError("无效插件变量")
                    plugin.update(
                        command=sys.executable, args=[str(program)], env={k: os.environ[k] for k in keys}
                    )
                else:
                    raise ValueError("未知传输协议")
                settings.servers.append(plugin)
        return settings
