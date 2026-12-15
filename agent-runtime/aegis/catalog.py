"""Only deployment-approved tools are addressable, even when a plugin advertises more."""

import asyncio
import hashlib
import re
from copy import deepcopy

from jsonschema import Draft202012Validator

from . import connectors
from .store import Conflict, dump


class Invalid(ValueError):
    """Safe, public parameter error."""


def digest(obj):
    return hashlib.sha256(dump(obj).encode()).hexdigest()


def step(tool, args=None, server="linux"):
    return {"serverId": server, "tool": tool, "args": args or {}}


BUILTINS = [
    {
        "id": "disk-check",
        "name": "磁盘与大文件",
        "description": "检查授权目录所在分区，再列出目录内最大的十个文件。",
        "steps": [step("disk_usage"), step("find_large_files", {"path": "$steps.0.path", "limit": 10})],
    },
    {
        "id": "health-check",
        "name": "系统健康巡检",
        "description": "采集磁盘、内存和进程占用。",
        "steps": [step("disk_usage"), step("memory_usage"), step("process_list")],
    },
    {
        "id": "save-report",
        "name": "审批保存巡检快照",
        "description": "采集磁盘与内存证据，审批通过后写入本机快照目录。",
        "steps": [step("disk_usage"), step("memory_usage"), step("save_snapshot", server="reports")],
    },
]
for item in BUILTINS:
    item.update(nodeId="local", builtin=True)


def resolve(value, previous, *, checking=False):
    if isinstance(value, dict):
        return {k: resolve(v, previous, checking=checking) for k, v in value.items()}
    if isinstance(value, list):
        return [resolve(v, previous, checking=checking) for v in value]
    if not isinstance(value, str) or not value.startswith("$steps"):
        return value
    parts = value.split(".")
    if (
        len(parts) < 3
        or parts[0] != "$steps"
        or not re.fullmatch(r"[0-9]{1,2}", parts[1])
        or int(parts[1]) >= len(previous)
        or any(not p for p in parts[2:])
    ):
        raise Invalid("步骤引用必须指向已有步骤的结果字段")
    if checking:
        return value
    current = previous[int(parts[1])]["result"]
    for key in parts[2:]:
        if isinstance(current, dict) and key in current:
            current = current[key]
        elif isinstance(current, list) and re.fullmatch("[0-9]{1,6}", key) and int(key) < len(current):
            current = current[int(key)]
        else:
            raise Invalid("步骤引用的结果字段不存在")
    return current


def local_schema(value):
    if isinstance(value, list):
        return all(local_schema(v) for v in value)
    if not isinstance(value, dict):
        return True
    for k, v in value.items():
        if k in ("$ref", "$dynamicRef", "$recursiveRef") and (
            not isinstance(v, str) or not v.startswith("#/")
        ):
            return False
        if k == "$id":
            return False
        if not local_schema(v):
            return False
    return True


class Catalog:
    def __init__(self, settings, store):
        self.settings, self.store = settings, store
        self.configs = {c["id"]: c for c in settings.servers}
        self.locks = {key: asyncio.Lock() for key in self.configs}
        self.servers = {
            key: self.view(c, store.enabled(key, c["enabled"])) for key, c in self.configs.items()
        }

    @staticmethod
    def view(cfg, on):
        return {
            **{k: cfg[k] for k in ("id", "nodeId", "name", "transport")},
            "enabled": on,
            "status": "OFFLINE" if on else "DISABLED",
            "tools": [],
        }

    async def load(self):
        await asyncio.gather(
            *(self.change(k, "refresh") for k, s in self.servers.items() if s["enabled"])
        )

    async def change(self, key, action, actor=None):
        if key not in self.configs or action not in {"enable", "disable", "refresh"}:
            raise KeyError(key)
        async with self.locks[key]:
            cfg = self.configs[key]
            if action == "refresh":
                if not self.servers[key]["enabled"]:
                    raise Conflict("先启用此服务")
                if actor:
                    with self.store.db:
                        self.store.audit(actor, action, key)
            else:
                self.store.toggle(key, action == "enable", actor)
            server = self.view(cfg, action != "disable")
            if not server["enabled"]:
                self.servers[key] = server
                return server
            try:
                allowed = set(cfg["read"])
                tools = []
                definitions = await connectors.discover(cfg)
                self.check_output(definitions)
                for t in definitions:
                    write = (key, t["name"]) == ("reports", "save_snapshot")
                    if not write and t["name"] not in allowed:
                        continue
                    schema = t["inputSchema"]
                    if (
                        not re.fullmatch(r"[A-Za-z0-9_.-]{1,128}", t["name"])
                        or not local_schema(schema)
                        or schema.get("type") != "object"
                    ):
                        raise Invalid("不支持的工具名称或参数定义")
                    Draft202012Validator.check_schema(schema)
                    tools.append(
                        {
                            **t,
                            "description": t["description"][:1024],
                            "risk": "approval" if write else "read",
                        }
                    )
                if not tools:
                    raise Invalid("服务未提供已授权的工具")
                server.update(status="ONLINE", tools=tools)
            except (connectors.ConnectorError, Invalid) as exc:
                server["error"] = str(exc)
            except Exception:  # noqa: BLE001 - isolate invalid plugins at discovery
                server["error"] = "工具发现失败，请检查服务和参数定义"
            # Readers see either the prior complete catalog or this completed refresh.
            self.servers[key] = server
            return server

    def check_output(self, payload):
        """Refuse responses that echo known service credentials, including in descriptions."""
        values = {self.settings.token, self.settings.api_key}
        for config in self.configs.values():
            values.add(config.get("token"))
            values.update(
                v
                for k, v in config.get("env", {}).items()
                if k.endswith(("_PASSWORD", "_SECRET", "_TOKEN", "_API_KEY"))
            )
        encoded = dump(payload)
        if any(dump(v)[1:-1] in encoded for v in values if v and len(v) >= 8):
            raise Invalid("服务返回包含已配置的凭据，已阻止展示和保存")

    def tool(self, node, server, name):
        s = self.servers.get(server)
        if not s or s["nodeId"] != node:
            raise Invalid("工具与目标节点不匹配")
        if s["status"] != "ONLINE":
            raise Conflict("工具服务已停用或离线")
        for t in s["tools"]:
            if t["name"] == name:
                return t
        raise Invalid("服务未授权该工具")

    def validate(self, node, s, *, template=False):
        key = s["serverId"]
        t = self.tool(node, key, s["tool"])
        fingerprint = digest([self.configs[key], t])
        if s.get("_pin", fingerprint) != fingerprint:
            raise Conflict("工具定义或连接配置已变更，请重新创建任务")
        schema = t["inputSchema"]
        args = s["args"]
        if len(dump(args).encode()) > 65536:
            raise Invalid("工具参数过大")
        # The SDK often omits additionalProperties on closed Python signatures.
        props = schema.get("properties", {})
        if props and "additionalProperties" not in schema and set(args) - set(props):
            raise Invalid("工具参数含未知字段")
        if not template or "$steps" not in dump(args):
            if not Draft202012Validator(schema).is_valid(args):
                raise Invalid("工具参数不符合定义")
        elif set(schema.get("required", [])) - set(args):
            raise Invalid("缺少必填参数")
        return {**s, "_pin": fingerprint, "_risk": t["risk"]}

    def workflows(self):
        return BUILTINS + self.store.workflows()

    def prepare(self, workflow):
        planned = []
        for s in deepcopy(workflow["steps"]):
            resolve(s["args"], planned, checking=True)
            if (
                s["serverId"] == "reports"
                and workflow.get("builtin")
                and workflow["id"] == "save-report"
            ):
                t = self.tool(workflow["nodeId"], s["serverId"], s["tool"])
                planned.append({**s, "_pin": digest([self.configs["reports"], t]), "_risk": "approval"})
            else:
                bound = self.validate(workflow["nodeId"], s, template=True)
                if bound["_risk"] != "read":
                    raise Invalid("自定义工作流仅支持只读工具")
                planned.append(bound)
        return planned

    def functions(self, node):
        routes = {}
        tools = []
        for server in self.servers.values():
            if server["nodeId"] != node or server["status"] != "ONLINE":
                continue
            for t in server["tools"]:
                if t["risk"] != "read":
                    continue
                name = re.sub(r"[^A-Za-z0-9_-]", "_", f"t{len(tools)}_{server['id']}__{t['name']}")[:64]
                routes[name] = {
                    "serverId": server["id"],
                    "tool": t["name"],
                    "_pin": digest([self.configs[server["id"]], t]),
                }
                tools.append(
                    {
                        "type": "function",
                        "function": {
                            "name": name,
                            "description": t["description"][:400],
                            "parameters": t["inputSchema"],
                        },
                    }
                )
        if not tools:
            raise Conflict("此节点没有在线的只读工具")
        if len(tools) > 128:
            raise Conflict("单节点模型工具数量超过上限")
        return routes, tools
