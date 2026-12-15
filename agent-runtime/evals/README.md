# 中文巡检评测

[100 条固定场景](cases.jsonl)覆盖磁盘、内存、大文件、进程、服务状态和多工具组合。每行包含问题、场景编号、预期工具与参数。22 条可直接交给内置只读工作流，分别是磁盘与大文件 12 条、系统健康巡检 10 条。

在 `agent-runtime` 目录使用 Python 3.11+ 运行。评测脚本只依赖标准库。

```bash
python evals/evaluate.py
python -m unittest discover -s evals -v
```

默认离线检查场景唯一性、参数、五个工具的本地函数签名，以及两个只读工作流的实际步骤。脚本不会请求服务，输出中的 `modelScore` 为 `null`。

## 运行实际任务

在隔离的测试环境启动运行时，向评测进程注入与该服务一致的 `AGENT_RUNTIME_TOKEN`。默认连接本机 19100 端口，可通过 `AGENT_RUNTIME_URL` 指定受信服务根地址。评测使用独立用户编号 `9900001`，仅声明 `chat:send` 和 `tool:exec:read`。可用 `--user` 更换测试编号。

```bash
python evals/evaluate.py --mode workflow --case DF01 --case H01
python evals/evaluate.py --mode workflow --report workflow-results.json
```

显式指定 `--mode model` 才会提交 Agent 任务。此模式会调用运行时配置的模型，可能产生费用，并将测试问题与工具证据交给模型服务。建议先限定一个场景，确认测试节点和授权目录后再跑全量。

```bash
python evals/evaluate.py --mode model --case F09
python evals/evaluate.py --mode model --limit 5
python evals/evaluate.py --mode model --report model-results.json
```

## 判定标准

评测器通过 `POST /v2/runs` 提交任务，再用详情接口核对终态、节点、实际 `tool_result` 事件、工具与参数、结果字段以及回答中的证据编号。每个预期工具都要取得证据，回答须引用全部证据，且不能引用不存在的编号。服务状态依赖操作系统和已安装的服务，环境不可用时任务会计入失败。评测不会自动核验自然语言中的每个结论或换算结果。

报告包含场景集 SHA-256、任务编号、耗时和失败类别，不保存服务令牌、原始工具结果或模型回答。退出码 `0` 表示所有选定检查通过，`1` 表示有失败场景，`2` 表示配置或检查条件不满足。工作流结果只反映固定步骤执行情况，模型表现需单独评测。
