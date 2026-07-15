# 智能运维 Agent 商业级完整项目

本项目严格按《智能运维 Agent 功能需求文档（终稿版）》落地，采用 Vue 3 + TypeScript + Element Plus、Spring Boot、MCP-like Tool Registry、Safety Gateway、审批闭环、Agent Run 状态机、Java OS Tool Executor、openGauss/MySQL、Redis、Chroma/Milvus 适配层的 B/S 架构。

## 目录

```text
os-agent-enterprise/
├── backend/                 # Spring Boot 控制平面：认证、权限、Agent 编排、安全、审批、审计、知识库、报表
├── executor/                # Java OS Tool Executor：受限账户执行结构化 ToolCall，禁止 shell 拼接
├── frontend/                # Vue 3 + TS + Element Plus 商业控制台
├── db/                      # openGauss/MySQL 兼容建表、种子数据、策略/工具初始化
├── deploy/                  # 麒麟 V11 + LoongArch 部署文件、systemd、nginx、sudoers、env、podman-compose
├── scripts/                 # 构建、启动、冒烟验证、安全回归脚本
├── docs/                    # 架构、接口、安全、验收、运维手册
└── tests/                   # Postman、JUnit、前端 E2E、安全用例说明
```

## 已实现能力

- 用户、角色、权限、JWT 登录、菜单级与动作级权限。
- 对话式运维工作台：节点选择、模型选择、消息发送、SSE 状态流、计划预览、证据引用、报告导出。
- Agent Run 全状态机：CREATED、INPUT_CHECKING、COLLECTING_CONTEXT、PLANNING、SAFETY_CHECKING、WAITING_APPROVAL、APPROVED、EXECUTING、VERIFYING、SUCCESS、BLOCKED、FAILED、CANCELLED、TIMEOUT、ROLLBACK_REQUIRED。
- MCP-like Tool Registry：工具元数据、Schema、风险等级、执行账户、审批策略、dry_run。
- Safety Gateway：自然语言风险、Prompt Injection、路径越界、敏感路径、危险命令、工具参数、审批策略、输出脱敏。
- Java OS Tool Executor：固定命令模板 + `ProcessBuilder(List<String>)`，不接收 shell 字符串。
- 审批中心：高危动作生成审批单，审批后签发一次性 execution_token。
- 审计追踪：会话、计划、状态转换、工具调用、安全决策、审批、知识库、导出均落库。
- 知识库/RAG：上传、切块、检索、引用，支持 Chroma/Milvus 适配配置。
- 部署：Nginx、systemd、sudoers 最小权限账户、环境变量、麒麟 V11/LoongArch 初始化。

## 快速启动（开发演示）

```bash
cd os-agent-enterprise
cp deploy/env/backend.env.example backend/.env
cp deploy/env/executor.env.example executor/.env
bash scripts/build-all.sh
bash scripts/start-demo.sh
```

首次启动前请在本机配置数据库、JWT 签名密钥、执行器共享密钥和管理员初始密码（INITIAL_ADMIN_PASSWORD）。

## 商业级安全边界

1. LLM 不直接执行命令，只能输出结构化意图、计划和 ToolCall JSON。
2. Safety Gateway 进行规则引擎裁决；LLM 判断只作为辅助。
3. Executor 不接收 shell 字符串，所有命令均由固定模板和参数数组构造。
4. 高危动作必须 dry_run + 审批 + 一次性 execution_token。
5. CRITICAL 默认阻断；禁止删除根目录、系统目录、openGauss WAL/数据目录、递归 chmod/chown 系统目录。
6. 只保存可审计决策摘要，不保存模型私有隐式推理链。

## 生产部署

详见：

- `deploy/kylin/init-kylin.sh`
- `deploy/systemd/os-agent-backend.service`
- `deploy/systemd/os-agent-executor.service`
- `deploy/nginx/os-agent.conf`
- `deploy/sudoers/os-agent`
- `docs/DEPLOYMENT.md`

## 重要说明

项目默认提供 Mock LLM 与真实 OpenAI-Compatible 网关两种模式。配置 `LLM_PROVIDER=qwen|deepseek|mock` 即可切换。Executor 默认可在开发机安全运行；生产启用受限账户和 sudoers 白名单。

## 2026-05-30 UI / 架构严格对齐增强

本版本在原项目基础上完成 UI 高保真与架构把控增强：

- 已将需求文档中的架构图、状态图、ER 图和 9 张 UI 设计图归档到 `docs/design-reference/`。
- 前端已按设计图重构为商业级控制台：深蓝侧栏、顶部状态栏、卡片看板、三栏对话工作台、审批详情、审计趋势、知识库管理、工具/策略管理、系统管理。
- 新增 `docs/UI_ALIGNMENT.md`：逐页面说明设计图与实现页面的对应关系。
- 新增 `docs/ARCHITECTURE_ALIGNMENT.md`：说明 B/S 架构图、多智能体状态图、Safety Gateway、Tool Registry、Executor 与项目模块的映射。
- 原 Spring Boot 后端、Executor、数据库脚本、部署脚本保持兼容；前端页面以接口接入为目标，同时内置演示数据保证 UI 可独立预览。
