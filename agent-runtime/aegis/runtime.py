"""Single scheduler. Every LangGraph transition checkpoints to the event store."""

import asyncio
from typing import TypedDict
from uuid import uuid4

from langgraph.graph import END, START, StateGraph

from . import connectors, model
from .catalog import Catalog, Invalid, digest, resolve
from .store import Conflict, Store, dump, now

PENDING = "WAITING_APPROVAL"
ACTIVE = {"QUEUED", "RUNNING", PENDING}


class Cursor(TypedDict):
    id: str
    route: str


def summary(run):
    lines = []
    for e in run["_evidence"]:
        result = e["result"]
        description = f"{e['serverId']}.{e['tool']} 已返回结果"
        if e["serverId"] == "linux":
            if e["tool"] == "disk_usage":
                description = f"{result.get('mountPoint', result['path'])} 磁盘使用率 {result['usedPercent']}%，可用 {result['freeBytes']:,} 字节"
            elif e["tool"] == "memory_usage":
                description = f"内存使用率 {result['usedPercent']}%"
            elif e["tool"] == "process_list":
                description = f"采集到 {len(result['processes'])} 个进程"
            elif e["tool"] == "find_large_files":
                files = result["files"]
                description = f"扫描 {result['scannedFiles']} 个文件，跳过 {result['skipped']} 项"
                if result["truncated"]:
                    description += "，仅覆盖部分目录"
                if files:
                    description += (
                        f"。已扫描文件中最大的是 {files[0]['path']}（{files[0]['sizeBytes']:,} 字节）"
                    )
        elif e["serverId"] == "reports":
            description = f"快照已保存，编号 {result['snapshotId']}"
        lines.append(f"[{e['evidenceId']}] {description}")
    return "\n".join(lines)


class Runtime:
    def __init__(self, settings):
        self.settings = settings
        self.store = Store(settings.data)
        self.catalog = Catalog(settings, self.store)
        self.jobs = {}
        self.slots = asyncio.Semaphore(settings.concurrency)
        graph = StateGraph(Cursor)
        for name, fn in (
            ("route", self.route),
            ("plan", self.plan),
            ("execute", self.execute),
            ("finish", self.finish),
        ):
            graph.add_node(name, fn)
        graph.add_edge(START, "route")
        graph.add_conditional_edges(
            "route",
            lambda c: c["route"],
            {"plan": "plan", "execute": "execute", "finish": "finish", "stop": END},
        )
        graph.add_edge("plan", "route")
        graph.add_edge("execute", "route")
        graph.add_edge("finish", END)
        self.graph = graph.compile()

    async def start(self):
        await self.catalog.load()
        self.expire()
        for status in ("QUEUED", "RUNNING"):
            for key in self.store.ids(status):
                run = self.store.get(key)
                if run.get("_writing"):
                    self.fail(key, "上次写入结果未确认，请核对快照目录")
                else:
                    self.schedule(key)
        self.sweeper = asyncio.create_task(self.sweep())

    async def sweep(self):
        while True:
            await asyncio.sleep(5)
            self.expire()

    def expire(self):
        for key in self.store.ids(PENDING):
            run = self.store.get(key)
            if run["approval"]["expiresAt"] <= now():
                run.pop("approval")
                run["status"] = "EXPIRED"
                self.store.save(run, "expired", "审批已过期，未执行写入", expected=PENDING)

    async def close(self):
        tasks = [*self.jobs.values(), self.sweeper]
        for task in tasks:
            task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)
        self.store.close()

    def create(self, body, user, permissions):
        node = body["nodeId"]
        if body["mode"] == "workflow":
            flow = next(
                (
                    f
                    for f in self.catalog.workflows()
                    if f["id"] == body.get("workflowId") and f["nodeId"] == node
                ),
                None,
            )
            if not flow:
                raise Invalid("未找到此节点的工作流")
            steps = self.catalog.prepare(flow)
            if any(s["_risk"] == "approval" for s in steps) and "tool:exec:change" not in permissions:
                raise PermissionError()
        else:
            if not body["input"].strip() or body.get("workflowId"):
                raise Invalid("Agent 模式请提供问题，勿指定工作流")
            if not self.settings.model_available:
                raise Conflict("尚未配置模型，请选择巡检工作流")
            self.catalog.functions(node)
            steps = []
        if len(self.jobs) >= 64:
            raise Conflict("队列已满，请稍后重试")
        key = uuid4().hex
        run = {
            **body,
            "id": key,
            "status": "QUEUED",
            "createdAt": now(),
            "_owner": user,
            "_permissions": sorted(permissions),
            "_steps": steps,
            "_evidence": [],
            "_next": 0,
            "_turns": 0,
            "_tokens": 0,
            "_messages": [{"role": "user", "content": body["input"]}] if not steps else [],
        }
        self.store.save(
            run,
            "queued",
            "任务已入队",
            {
                "actor": user,
                "nodeId": node,
                "mode": body["mode"],
                "steps": [s["serverId"] + "." + s["tool"] for s in steps],
            },
        )
        self.schedule(key)
        return run

    def schedule(self, key):
        task = self.jobs[key] = asyncio.create_task(self.work(key))

        def done(finished):
            if self.jobs.get(key) is finished:
                self.jobs.pop(key, None)

        task.add_done_callback(done)

    def fail(self, key, message):
        run = self.store.get(key)
        status = run["status"]
        if status not in {"QUEUED", "RUNNING"}:
            return
        if run.get("_writing"):
            run["status"] = "NEEDS_REVIEW"
            message += "。写入结果待人工核查，不会自动重试"
        else:
            run["status"] = "FAILED"
        run.update(error=message)
        self.store.save(run, "error", message, {"completed": run["_next"]}, expected=status)

    async def work(self, key):
        try:
            async with self.slots, asyncio.timeout(self.settings.timeout):
                run = self.store.get(key)
                status = run["status"]
                if status not in {"QUEUED", "RUNNING"}:
                    return
                run["status"] = "RUNNING"
                self.store.save(
                    run,
                    "running",
                    "从检查点继续" if run.get("_seq", 0) > 1 else "开始执行",
                    expected=status,
                )
                await self.graph.ainvoke({"id": key, "route": ""}, {"recursion_limit": 100})
        except TimeoutError:
            self.fail(key, "任务超时")
        except (Invalid, Conflict, connectors.ConnectorError, model.ModelError) as exc:
            self.fail(key, str(exc))
        except Exception as exc:  # noqa: BLE001 - close failed jobs without exposing third-party errors
            self.fail(key, f"任务执行异常（{type(exc).__name__}），请检查服务配置和工具返回值")

    async def route(self, cursor):
        run = self.store.get(cursor["id"])
        if run["status"] != "RUNNING":
            route = "stop"
        elif run["_next"] < len(run["_steps"]):
            route = "execute"
        elif run["mode"] == "agent" and not run.get("_answer"):
            route = "plan"
        else:
            route = "finish"
        return {"route": route}

    async def plan(self, cursor):
        run = self.store.get(cursor["id"])
        if run["status"] != "RUNNING":
            return {}
        run["_turns"] += 1
        if run["_turns"] > self.settings.max_turns:
            raise model.ModelError("模型调用轮数已达上限")
        self.store.save(
            run, "model", "请求模型选择工具或总结证据", {"turn": run["_turns"]}, expected="RUNNING"
        )
        steps, answer = await model.plan(self.settings, self.catalog, run)
        run["_steps"].extend(steps)
        run["_answer"] = answer
        self.store.save(
            run,
            "plan",
            "模型已选择只读工具" if steps else "已检查回答中的证据编号",
            {"tools": [s["serverId"] + "." + s["tool"] for s in steps], "tokens": run["_tokens"]},
            expected="RUNNING",
        )
        return {}

    def bound_step(self, run):
        s = run["_steps"][run["_next"]].copy()
        if "tool:exec:read" not in run["_permissions"]:
            raise Invalid("未授权读取")
        if s["_risk"] == "approval":
            if "tool:exec:change" not in run["_permissions"] or run.get("workflowId") != "save-report":
                raise Invalid("未授权写入")
            s["args"] = {
                "run_id": run["id"],
                "snapshot": {"nodeId": run["nodeId"], "observations": list(run["_evidence"])},
            }
        elif run["mode"] == "workflow":
            s["args"] = resolve(s["args"], run["_evidence"])
        return self.catalog.validate(run["nodeId"], s)

    async def execute(self, cursor):
        run = self.store.get(cursor["id"])
        if run["status"] != "RUNNING":
            return {}
        s = self.bound_step(run)
        call = {k: s[k] for k in ("serverId", "tool", "args")}
        if s["_risk"] == "approval":
            if not run.get("_approved"):
                approval = {
                    "id": uuid4().hex,
                    "tool": s["serverId"] + "." + s["tool"],
                    "args": s["args"],
                    "expiresAt": now(self.settings.approval_ttl),
                }
                run.update(status=PENDING, approval=approval, _pending=digest([s, approval]))
                self.store.save(run, "approval", "保存快照需要审批", approval, expected="RUNNING")
                return {}
            if digest([s, run["_approved"]]) != run["_pending"]:
                raise Conflict("审批内容已变更")
            if run["_approved"]["expiresAt"] <= now():
                run["status"] = "EXPIRED"
                self.store.save(run, "expired", "审批已过期，未执行写入", expected="RUNNING")
                return {}
            run["_writing"] = True
        self.store.save(run, "tool_call", f"调用 {s['serverId']}.{s['tool']}", call, expected="RUNNING")
        result = await connectors.invoke(self.catalog.configs[s["serverId"]], s["tool"], s["args"])
        self.catalog.check_output(result)
        if len(dump(result).encode()) > 65536:
            raise Invalid("证据超出 64 KiB，缩小查询范围后重试")
        evidence = {**call, "evidenceId": f"E{run['_next'] + 1}", "result": result}
        run["_evidence"].append(evidence)
        if run["mode"] == "agent":
            run["_messages"].append(
                {
                    "role": "tool",
                    "tool_call_id": s["_call"],
                    "content": dump({"evidenceId": evidence["evidenceId"], "result": result}),
                }
            )
        run["_next"] += 1
        run["_writing"] = False
        self.store.save(
            run, "tool_result", f"已采集证据 {evidence['evidenceId']}", evidence, expected="RUNNING"
        )
        return {}

    async def finish(self, cursor):
        run = self.store.get(cursor["id"])
        if run["status"] != "RUNNING":
            return {}
        run.update(status="SUCCEEDED", answer=run.get("_answer") or summary(run))
        self.store.save(
            run,
            "completed",
            "执行完成",
            {"evidenceCount": run["_next"], "tokens": run["_tokens"]},
            expected="RUNNING",
        )
        return {}

    def decision(self, run, body, actor):
        approval = run.get("approval")
        if run["status"] != PENDING or not approval or body["approvalId"] != approval["id"]:
            raise Conflict("该审批已处理、过期或标识不匹配")
        if approval["expiresAt"] <= now():
            self.expire()
            raise Conflict("审批已过期")
        approve = body["decision"] == "approve"
        if approve:
            if digest([self.bound_step(run), approval]) != run["_pending"]:
                raise Conflict("审批内容已变更")
            run["_approved"] = approval
        run.pop("approval")
        run["status"] = "QUEUED" if approve else "REJECTED"
        self.store.save(
            run,
            "decision",
            "审批通过" if approve else "审批驳回",
            {"actor": actor, **body},
            expected=PENDING,
        )
        if approve:
            self.schedule(run["id"])
        return run

    def cancel(self, run, actor):
        status = run["status"]
        if status not in ACTIVE:
            raise Conflict("任务已结束")
        if run.get("_writing"):
            raise Conflict("已开始写入，请等待结果")
        run.pop("approval", None)
        run["status"] = "CANCELLED"
        self.store.save(run, "cancelled", "任务已取消", {"actor": actor}, expected=status)
        task = self.jobs.get(run["id"])
        if task:
            task.cancel()
        return run
