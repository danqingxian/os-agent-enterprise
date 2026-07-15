# 架构说明

## 分层

1. Web Console：Vue 3 + TypeScript + Element Plus。
2. Nginx：静态资源、反向代理、SSE 透传、限流、访问日志。
3. Spring Boot Backend：认证授权、Agent API、LangChain4j/LLM Gateway 适配、LangGraph4j 状态图边界、RAG、安全、审批、审计。
4. Data：openGauss/MySQL、Redis、Chroma/Milvus。
5. Managed Linux Node：Java OS Tool Executor、systemd、最小权限账户、sudoers allowlist。

## 关键链路

用户输入 -> InputGuard -> IntentAgent -> ContextCollector -> Planner -> ToolSelector -> SafetyGateway -> Approval/Executor -> ResultVerifier -> Explainer -> Audit。

## 不保存模型私有隐式推理

系统只记录结构化意图、计划 JSON、策略命中、工具入参、结果摘要、哈希和审批证据。
