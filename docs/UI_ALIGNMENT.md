# UI 设计图严格对齐说明

> **历史资料** · 早期 Java 工作台界面设计对照，图稿仅供参考。当前页面见[前端源码](../frontend/src/views/)，旧版联调见[验收清单](ACCEPTANCE.md)，新版工作流与插件管理见[智能巡检 V2](RUNTIME.md)。

本次增强以需求文档第 10 章 UI 设计与附件设计图为基准，对前端控制台进行商业级细化，不再采用简单骨架页。设计源图已经归档到 `docs/design-reference/`，便于验收时逐页核对。

## 全局布局对齐

- 深蓝色固定左侧导航：Logo、一级菜单、审批红色角标、底部用户信息，与 UI 图保持一致。
- 顶部白色状态栏：面包屑、连接正常、通知铃铛、帮助、用户头像、admin 下拉。
- 主内容区：浅灰背景 + 白色卡片 + 细边框 + 弱阴影，统一 Element Plus 风格。
- 页面尺度：按 1920px 设计图比例组织，核心页面采用 240px 侧栏、64px 顶栏、卡片栅格布局。
- 状态体系：在线/离线、成功/失败、低/中/高/严重风险、待审批/进行中/已完成等统一标签颜色。

## 页面逐项对齐

| 设计图 | 对应页面 | 已落实内容 |
|---|---|---|
| 04-chat-workspace.png | `/chat` 对话工作台 | 左侧会话列表、中间对话/执行计划/证据表、底部输入框、右侧当前节点/系统概览/快捷操作/最近告警。 |
| 05-node-overview.png | `/dashboard` 节点总览 | 节点 KPI、节点表格、健康环形图、告警统计、拓扑图、资源趋势、告警列表。 |
| 06-task-session.png | `/runs` 任务与会话 | 顶部筛选、任务 KPI、左侧任务列表、中间任务详情、步骤进度、右侧任务状态分布和快捷操作。 |
| 07-approval-center.png | `/approvals` 审批中心 | 左侧筛选、中间审批卡片、右侧审批详情、执行计划、风险说明、证据表、审批操作按钮。 |
| 08-audit-log.png | `/audit` 审计日志 | 操作/安全/策略/系统审计 Tabs、复合筛选、日志表格、统计卡、风险分布、最近拦截、导出策略。 |
| 09-knowledge-base.png | `/knowledge` 知识库管理 | 目录侧栏、存储空间、总览 KPI、知识库列表、最近文档、文档类型分布、命中率趋势、检索配置。 |
| 10-tool-management.png | `/tools` 工具管理 | 工具 KPI、筛选栏、工具表格、工具详情预览、风险分布、分类分布、调用趋势。 |
| 11-policy-management.png | `/policies` 策略管理 | 策略 KPI、策略表格、风险分布、类型分布、触发趋势、模板推荐、最近触发策略。 |
| 12-system-management.png | `/users` 系统管理 | 用户 KPI、用户表、角色分布、权限概览、节点管理、模型配置、系统参数、安全策略、备份与恢复、通知设置、关于系统。 |

## 交互把控

- 页面均保留筛选、刷新、导出、新增、详情、编辑、更多等设计图中的商业化操作入口。
- 审批页保留“驳回 / 待补充 / 通过并执行 / 通过并计划执行”四类关键操作。
- 对话页严格保留“深度思考（推荐）”开关、附件、节点选择、知识库选择和发送按钮。
- 工具/策略页保留启停、测试、导入、详情预览、模板推荐，匹配文档中的工具注册与 Safety Gateway 管理要求。

## 权限码落点

当前 UI 已按文档第 10.6 节进行按钮级拆分，后续接入真实权限时可直接绑定：

- dashboard:view
- chat:send / chat:cancel / chat:retry / chat:export
- node:view / node:test / node:add
- run:view / run:cancel / run:retry / run:export
- approval:view / approval:approve / approval:reject / approval:supplement / approval:execute
- tool:view / tool:create / tool:update / tool:dry-run / tool:history
- safety:view / safety:create / safety:update / safety:test / safety:status
- audit:view / audit:export
- knowledge:view / knowledge:upload / knowledge:reindex / knowledge:search
- system:user / system:role / system:setting / system:backup

## 验收建议

1. 浏览器宽度使用 1920px，逐页打开 `/chat`、`/dashboard`、`/runs`、`/approvals`、`/audit`、`/knowledge`、`/tools`、`/policies`、`/users`。
2. 与 `docs/design-reference/` 中对应图片进行视觉核查。
3. 检查字段是否覆盖文档中的主要字段、筛选项、操作按钮和权限码。
4. 检查高危动作是否在 UI 中呈现风险说明、执行计划、dry_run/证据区、审批闭环与回滚提示。
