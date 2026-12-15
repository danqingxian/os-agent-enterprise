"""Private runtime API behind the Spring authentication gateway."""

import asyncio
import secrets
from contextlib import asynccontextmanager
from dataclasses import dataclass
from typing import Annotated, Literal

from fastapi import Depends, FastAPI, Header, HTTPException, Query, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse, PlainTextResponse, StreamingResponse
from pydantic import BaseModel, ConfigDict, Field

from .catalog import BUILTINS, Invalid
from .config import ID, Settings
from .runtime import PENDING, Runtime
from .store import Conflict, dump

Identifier = Annotated[str, Field(pattern=ID)]


class Input(BaseModel):
    model_config = ConfigDict(extra="forbid", allow_inf_nan=False)


class Submission(Input):
    mode: Literal["agent", "workflow"]
    nodeId: Identifier
    input: str = Field(default="", max_length=4000)
    workflowId: Identifier | None = None


class Decision(Input):
    approvalId: str = Field(min_length=1, max_length=64)
    decision: Literal["approve", "reject"]
    comment: str = Field(default="", max_length=1000)


class Step(Input):
    serverId: Identifier
    tool: str = Field(pattern=r"^[A-Za-z0-9_.-]{1,128}$")
    args: dict = Field(default_factory=dict)


class Workflow(Input):
    id: Identifier
    name: str = Field(min_length=1, max_length=80)
    description: str = Field(default="", max_length=500)
    nodeId: Identifier
    steps: list[Step] = Field(min_length=1, max_length=16)


@dataclass
class Actor:
    user: str
    permissions: set[str]

    def require(self, *codes):
        if not self.permissions.issuperset(codes):
            raise PermissionError()


def identity(
    request: Request,
    authorization: str = Header(""),
    x_aegis_user: str = Header(""),
    x_aegis_permissions: str = Header(""),
):
    token = request.app.state.runtime.settings.token
    if not (
        secrets.compare_digest(authorization.encode(), ("Bearer " + token).encode())
        and x_aegis_user.isascii()
        and x_aegis_user.isdigit()
        and len(x_aegis_user) <= 20
    ):
        raise HTTPException(401, "服务身份无效")
    return Actor(x_aegis_user, {p.strip() for p in x_aegis_permissions.split(",") if p.strip()})


User = Annotated[Actor, Depends(identity)]


def create_app(settings=None):
    @asynccontextmanager
    async def lifespan(app):
        rt = app.state.runtime = Runtime(settings or Settings.load())
        await rt.start()
        try:
            yield
        finally:
            await rt.close()

    app = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)

    def service() -> Runtime:
        return app.state.runtime

    @app.exception_handler(RequestValidationError)
    async def malformed(request, exc):
        return JSONResponse({"detail": "请求字段、长度或类型错误"}, 422)

    @app.exception_handler(PermissionError)
    async def denied(request, exc):
        return JSONResponse({"detail": "当前账号无此权限"}, 403)

    @app.exception_handler(KeyError)
    async def missing(request, exc):
        return JSONResponse({"detail": "记录不存在或无权访问"}, 404)

    @app.exception_handler(Invalid)
    async def invalid(request, exc):
        return JSONResponse({"detail": str(exc)}, 400)

    @app.exception_handler(Conflict)
    async def conflict(request, exc):
        return JSONResponse({"detail": str(exc)}, 409)

    def fetch(key, actor):
        rt = service()
        rt.expire()
        run = rt.store.get(key)
        if not run or (
            run["_owner"] != actor.user
            and "audit:view" not in actor.permissions
            and not (run["status"] == PENDING and "approval:approve" in actor.permissions)
        ):
            raise KeyError(key)
        return run

    def public(run, detail=True):
        dto = {k: v for k, v in run.items() if not k.startswith("_")}
        if detail:
            dto["events"] = service().store.events(run["id"])
        else:
            dto.pop("approval", None)
        return dto

    @app.get("/health")
    async def health():
        return {"status": "UP"}

    @app.get("/v2/catalog")
    async def catalog(actor: User):
        rt = service()
        return {
            "permissions": sorted(actor.permissions),
            "modelAvailable": rt.settings.model_available,
            "servers": list(rt.catalog.servers.values()),
            "workflows": rt.catalog.workflows(),
        }

    @app.post("/v2/servers/{key}/{action}")
    async def change(key: str, action: str, actor: User):
        actor.require("tool:manage")
        return await service().catalog.change(key, action, actor.user)

    @app.post("/v2/workflows")
    async def register(body: Workflow, actor: User):
        actor.require("tool:manage")
        item = dict(body.model_dump(), builtin=False)
        if item["id"] in {w["id"] for w in BUILTINS}:
            raise Conflict("不能覆盖内置工作流")
        if not item["name"].strip() or len(dump(item).encode()) > 60000:
            raise Invalid("名称为空或定义过大")
        service().catalog.prepare(item)
        service().store.add(item, actor.user)
        return item

    @app.delete("/v2/workflows/{key}")
    async def delete(key: str, actor: User):
        actor.require("tool:manage")
        if key in {w["id"] for w in BUILTINS}:
            raise Conflict("不能删除内置工作流")
        service().store.delete(key, actor.user)
        return {"id": key}

    @app.post("/v2/runs")
    async def submit(body: Submission, actor: User):
        actor.require("chat:send", "tool:exec:read")
        return public(
            service().create(body.model_dump(exclude_none=True), actor.user, actor.permissions)
        )

    @app.get("/v2/runs")
    async def recent(actor: User):
        rt = service()
        rt.expire()
        return [
            public(r, False)
            for r in rt.store.recent(
                actor.user, "audit:view" in actor.permissions, "approval:approve" in actor.permissions
            )
        ]

    @app.get("/v2/runs/{key}")
    async def get(key: str, actor: User):
        return public(fetch(key, actor))

    @app.post("/v2/runs/{key}/cancel")
    async def cancel(key: str, actor: User):
        run = fetch(key, actor)
        if run["_owner"] != actor.user:
            raise PermissionError()
        return public(service().cancel(run, actor.user))

    @app.post("/v2/runs/{key}/decision")
    async def decide(key: str, body: Decision, actor: User):
        actor.require("approval:approve")
        run = service().store.get(key)
        if not run:
            raise KeyError(key)
        return public(service().decision(run, body.model_dump(), actor.user))

    @app.get("/v2/runs/{key}/events")
    async def events(key: str, actor: User, after: int = Query(0, ge=0, le=2147483647)):
        fetch(key, actor)

        async def stream():
            cursor = after
            deadline = asyncio.get_running_loop().time() + 24
            while True:
                try:
                    run = fetch(key, actor)
                except KeyError:
                    return
                for event in service().store.events(key, cursor):
                    cursor = event["seq"]
                    yield f"id: {cursor}\ndata: {dump(event)}\n\n"
                if (
                    run["status"] not in {"QUEUED", "RUNNING"}
                    or asyncio.get_running_loop().time() >= deadline
                ):
                    return
                await asyncio.sleep(0.25)

        return StreamingResponse(
            stream(),
            media_type="text/event-stream",
            headers={"Cache-Control": "no-store", "X-Accel-Buffering": "no"},
        )

    @app.get("/v2/runs/{key}/report")
    async def report(key: str, actor: User):
        actor.require("report:export")
        run = fetch(key, actor)
        lines = [
            "# AegisOS 巡检报告",
            "",
            f"- 任务 {key}",
            f"- 节点 {run['nodeId']}",
            f"- 状态 {run['status']}",
            f"- 更新时间 {run['updatedAt']}",
            f"- 执行方式 {run.get('workflowId', 'Agent')}",
            "",
        ]

        def literal(s):
            return "\n".join("    " + line for line in str(s).splitlines())

        lines.extend(
            [
                "## 输入",
                "",
                literal(run["input"] or "无备注"),
                "",
                "## 模型分析（请结合证据复核）" if run["mode"] == "agent" else "## 巡检结果",
                "",
                literal(run.get("error") or run.get("answer") or "未完成"),
                "",
                "## 执行记录",
                "",
            ]
        )
        for event in service().store.events(key):
            lines.extend(
                [
                    f"### {event['seq']} · {event['kind']} · {event['at']}",
                    "",
                    literal(event["message"]),
                    "",
                ]
            )
            if event["data"]:
                lines.extend([literal(dump(event["data"])), ""])
        return PlainTextResponse(
            "\n".join(lines),
            media_type="text/markdown",
            headers={"Content-Disposition": f'attachment; filename="aegis-{key}.md"'},
        )

    return app


app = create_app()
