package com.osagent.backend.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.UUID;

/**
 * AgentScope 2.0 事件协议的 Java 实现。
 * 支持 AG-UI 协议的事件类型，与前端类型化事件流对齐。
 *
 * 事件类型映射：
 * - REPLY_START      → 智能体开始新回复
 * - TEXT_BLOCK_START → 文本块开始
 * - TEXT_BLOCK_DELTA → 文本块增量（流式）
 * - TEXT_BLOCK_END   → 文本块结束
 * - THINKING_BLOCK_* → 思维链事件
 * - TOOL_CALL_START  → 工具调用开始
 * - TOOL_CALL_DELTA  → 工具调用参数增量
 * - TOOL_CALL_END    → 工具调用结束
 * - TOOL_RESULT_*    → 工具结果事件
 * - MODEL_CALL_START → 模型调用开始
 * - MODEL_CALL_END   → 模型调用结束
 * - REQUIRE_USER_CONFIRM → 等待用户确认
 * - REPLY_END        → 回复完成
 * - EXCEED_MAX_ITERS → 达到最大迭代次数
 * - CUSTOM           → 自定义事件
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AgentScopeEvent {

    public enum EventType {
        REPLY_START,
        TEXT_BLOCK_START,
        TEXT_BLOCK_DELTA,
        TEXT_BLOCK_END,
        THINKING_BLOCK_START,
        THINKING_BLOCK_DELTA,
        THINKING_BLOCK_END,
        TOOL_CALL_START,
        TOOL_CALL_DELTA,
        TOOL_CALL_END,
        TOOL_RESULT_START,
        TOOL_RESULT_TEXT_DELTA,
        TOOL_RESULT_END,
        MODEL_CALL_START,
        MODEL_CALL_END,
        REQUIRE_USER_CONFIRM,
        EXCEED_MAX_ITERS,
        REPLY_END,
        CUSTOM
    }

    // 基础字段
    private String id;
    private String type;
    private String createdAt;
    private String replyId;
    private String sessionId;

    // 文本/思维块字段
    private String blockId;
    private String delta;

    // 工具调用字段
    @JsonProperty("tool_call_id")
    private String toolCallId;
    @JsonProperty("tool_call_name")
    private String toolCallName;
    private String state;

    // 模型调用字段
    @JsonProperty("model_name")
    private String modelName;
    @JsonProperty("input_tokens")
    private Integer inputTokens;
    @JsonProperty("output_tokens")
    private Integer outputTokens;

    // 用户确认字段
    @JsonProperty("tool_calls")
    private Object toolCalls;

    // 自定义事件字段
    private String name;
    private Object value;

    // 会话信息
    private String agentName;
    private String agentRole;

    public AgentScopeEvent() {
        this.id = UUID.randomUUID().toString();
        this.createdAt = Instant.now().toString();
    }

    // === 工厂方法 ===

    public static AgentScopeEvent replyStart(String replyId, String sessionId, String agentName) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.REPLY_START.name();
        e.replyId = replyId;
        e.sessionId = sessionId;
        e.agentName = agentName;
        e.agentRole = "assistant";
        return e;
    }

    public static AgentScopeEvent textBlockStart(String replyId, String blockId) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.TEXT_BLOCK_START.name();
        e.replyId = replyId;
        e.blockId = blockId;
        return e;
    }

    public static AgentScopeEvent textBlockDelta(String replyId, String blockId, String delta) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.TEXT_BLOCK_DELTA.name();
        e.replyId = replyId;
        e.blockId = blockId;
        e.delta = delta;
        return e;
    }

    public static AgentScopeEvent textBlockEnd(String replyId, String blockId) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.TEXT_BLOCK_END.name();
        e.replyId = replyId;
        e.blockId = blockId;
        return e;
    }

    public static AgentScopeEvent thinkingBlockStart(String replyId, String blockId) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.THINKING_BLOCK_START.name();
        e.replyId = replyId;
        e.blockId = blockId;
        return e;
    }

    public static AgentScopeEvent thinkingBlockDelta(String replyId, String blockId, String delta) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.THINKING_BLOCK_DELTA.name();
        e.replyId = replyId;
        e.blockId = blockId;
        e.delta = delta;
        return e;
    }

    public static AgentScopeEvent thinkingBlockEnd(String replyId, String blockId) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.THINKING_BLOCK_END.name();
        e.replyId = replyId;
        e.blockId = blockId;
        return e;
    }

    public static AgentScopeEvent toolCallStart(String replyId, String toolCallId, String toolCallName) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.TOOL_CALL_START.name();
        e.replyId = replyId;
        e.toolCallId = toolCallId;
        e.toolCallName = toolCallName;
        return e;
    }

    public static AgentScopeEvent toolCallDelta(String replyId, String toolCallId, String delta) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.TOOL_CALL_DELTA.name();
        e.replyId = replyId;
        e.toolCallId = toolCallId;
        e.delta = delta;
        return e;
    }

    public static AgentScopeEvent toolCallEnd(String replyId, String toolCallId) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.TOOL_CALL_END.name();
        e.replyId = replyId;
        e.toolCallId = toolCallId;
        return e;
    }

    public static AgentScopeEvent toolResultStart(String replyId, String toolCallId, String toolCallName) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.TOOL_RESULT_START.name();
        e.replyId = replyId;
        e.toolCallId = toolCallId;
        e.toolCallName = toolCallName;
        return e;
    }

    public static AgentScopeEvent toolResultTextDelta(String replyId, String toolCallId, String delta) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.TOOL_RESULT_TEXT_DELTA.name();
        e.replyId = replyId;
        e.toolCallId = toolCallId;
        e.delta = delta;
        return e;
    }

    public static AgentScopeEvent toolResultEnd(String replyId, String toolCallId, String state) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.TOOL_RESULT_END.name();
        e.replyId = replyId;
        e.toolCallId = toolCallId;
        e.state = state;
        return e;
    }

    public static AgentScopeEvent modelCallStart(String replyId, String modelName) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.MODEL_CALL_START.name();
        e.replyId = replyId;
        e.modelName = modelName;
        return e;
    }

    public static AgentScopeEvent modelCallEnd(String replyId, String modelName, int inputTokens, int outputTokens) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.MODEL_CALL_END.name();
        e.replyId = replyId;
        e.modelName = modelName;
        e.inputTokens = inputTokens;
        e.outputTokens = outputTokens;
        return e;
    }

    public static AgentScopeEvent requireUserConfirm(String replyId, Object toolCalls) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.REQUIRE_USER_CONFIRM.name();
        e.replyId = replyId;
        e.toolCalls = toolCalls;
        return e;
    }

    public static AgentScopeEvent replyEnd(String replyId, String sessionId) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.REPLY_END.name();
        e.replyId = replyId;
        e.sessionId = sessionId;
        return e;
    }

    public static AgentScopeEvent exceedMaxIters(String replyId, String agentName) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.EXCEED_MAX_ITERS.name();
        e.replyId = replyId;
        e.agentName = agentName;
        return e;
    }

    public static AgentScopeEvent custom(String replyId, String name, Object value) {
        AgentScopeEvent e = new AgentScopeEvent();
        e.type = EventType.CUSTOM.name();
        e.replyId = replyId;
        e.name = name;
        e.value = value;
        return e;
    }

    // === Getters & Setters ===

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }

    public String getType() { return type; }
    public void setType(String type) { this.type = type; }

    public String getCreatedAt() { return createdAt; }
    public void setCreatedAt(String createdAt) { this.createdAt = createdAt; }

    public String getReplyId() { return replyId; }
    public void setReplyId(String replyId) { this.replyId = replyId; }

    public String getSessionId() { return sessionId; }
    public void setSessionId(String sessionId) { this.sessionId = sessionId; }

    public String getBlockId() { return blockId; }
    public void setBlockId(String blockId) { this.blockId = blockId; }

    public String getDelta() { return delta; }
    public void setDelta(String delta) { this.delta = delta; }

    public String getToolCallId() { return toolCallId; }
    public void setToolCallId(String toolCallId) { this.toolCallId = toolCallId; }

    public String getToolCallName() { return toolCallName; }
    public void setToolCallName(String toolCallName) { this.toolCallName = toolCallName; }

    public String getState() { return state; }
    public void setState(String state) { this.state = state; }

    public String getModelName() { return modelName; }
    public void setModelName(String modelName) { this.modelName = modelName; }

    public Integer getInputTokens() { return inputTokens; }
    public void setInputTokens(Integer inputTokens) { this.inputTokens = inputTokens; }

    public Integer getOutputTokens() { return outputTokens; }
    public void setOutputTokens(Integer outputTokens) { this.outputTokens = outputTokens; }

    public Object getToolCalls() { return toolCalls; }
    public void setToolCalls(Object toolCalls) { this.toolCalls = toolCalls; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public Object getValue() { return value; }
    public void setValue(Object value) { this.value = value; }

    public String getAgentName() { return agentName; }
    public void setAgentName(String agentName) { this.agentName = agentName; }

    public String getAgentRole() { return agentRole; }
    public void setAgentRole(String agentRole) { this.agentRole = agentRole; }
}
