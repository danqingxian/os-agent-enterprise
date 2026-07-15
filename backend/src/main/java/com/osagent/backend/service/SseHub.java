package com.osagent.backend.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * SSE 事件中心，支持两种事件格式：
 * 1. 旧格式（向后兼容）：{ name: "chunk|status|evidence|final|approval", data: {...} }
 * 2. AgentScope 格式（AG-UI 协议）：{ type: "TEXT_BLOCK_DELTA", replyId: "...", delta: "..." }
 *
 * 前端通过 URL 参数 ?format=agentscope 选择事件格式
 */
@Component
public class SseHub {
    private static final Logger log = LoggerFactory.getLogger(SseHub.class);
    private final ObjectMapper om = new ObjectMapper();

    /** 按 runId 存储 emitter 列表 */
    private final Map<Long, List<SseEmitter>> emitters = new ConcurrentHashMap<>();

    /** 按 runId 存储事件缓冲区（用于会话回放） */
    private final Map<Long, List<String>> eventBuffer = new ConcurrentHashMap<>();

    /** 按 runId 存储 SSE 连接就绪信号（用于同步异步执行与前端连接） */
    private final Map<Long, CompletableFuture<Void>> readySignals = new ConcurrentHashMap<>();

    /** 默认 buffer 大小（秒） */
    private static final int DEFAULT_BUFFER_SECONDS = 300;
    private static final int MAX_BUFFER_SIZE = 1000;

    /**
     * 注册 SSE 连接就绪信号，供 AgentService 等待前端连接
     */
    public void registerReadySignal(Long runId, CompletableFuture<Void> signal) {
        readySignals.put(runId, signal);
    }

    public SseEmitter subscribe(Long runId) {
        SseEmitter emitter = new SseEmitter(DEFAULT_BUFFER_SECONDS * 1000L);
        boolean isFirst = emitters.computeIfAbsent(runId, k -> new CopyOnWriteArrayList<>()).isEmpty();
        emitters.get(runId).add(emitter);

        emitter.onCompletion(() -> removeEmitter(runId, emitter));
        emitter.onTimeout(() -> removeEmitter(runId, emitter));
        emitter.onError(e -> {
            log.warn("[SSE] runId={} emitter error: {}", runId, e.getMessage());
            removeEmitter(runId, emitter);
        });

        // 通知等待中的异步执行线程：前端 SSE 已连接就绪
        CompletableFuture<Void> signal = readySignals.remove(runId);
        if (signal != null) {
            signal.complete(null);
            log.info("[SSE] runId={} 前端已连接，通知执行线程启动", runId);
        }

        // 重放已缓冲的事件，避免前端 SSE 连接建立前的事件丢失
        if (isFirst) {
            List<String> buffered = eventBuffer.getOrDefault(runId, List.of());
            if (!buffered.isEmpty()) {
                log.info("[SSE] runId={} 重放 {} 条缓冲事件给首个订阅者", runId, buffered.size());
                for (String event : buffered) {
                    try {
                        int colonIdx = event.indexOf(':');
                        if (colonIdx > 0) {
                            String eventName = event.substring(0, colonIdx);
                            String data = event.substring(colonIdx + 1);
                            emitter.send(SseEmitter.event().name(eventName).data(data));
                        }
                    } catch (IOException ex) {
                        log.warn("[SSE] runId={} 重放事件失败: {}", runId, ex.getMessage());
                        emitter.completeWithError(ex);
                        return emitter;
                    }
                }
            }
        }

        log.debug("[SSE] subscribe runId={}, current emitters={}", runId, emitters.getOrDefault(runId, List.of()).size());
        return emitter;
    }

    /**
     * 获取历史事件缓冲区（用于新客户端订阅时重放）
     */
    public List<String> getEventBuffer(Long runId) {
        return eventBuffer.getOrDefault(runId, List.of());
    }

    /**
     * 发射 AgentScope 格式事件（AG-UI 协议）
     */
    public void emitAgentScope(Long runId, AgentScopeEvent event) {
        try {
            String json = om.writeValueAsString(event);
            for (SseEmitter emitter : emitters.getOrDefault(runId, List.of())) {
                try {
                    emitter.send(SseEmitter.event()
                        .name(event.getType())
                        .data(json));
                } catch (IOException ex) {
                    emitter.completeWithError(ex);
                }
            }
            // 缓冲区事件用于回放
            bufferEvent(runId, event.getType() + ":" + json);
        } catch (Exception e) {
            log.warn("[SSE] emitAgentScope failed: {}", e.getMessage());
        }
    }

    /**
     * 发射 AgentScope 格式事件（便捷方法，直接传对象）
     */
    public void emit(Long runId, AgentScopeEvent event) {
        emitAgentScope(runId, event);
    }

    /**
     * 兼容旧格式：发射事件（保持向后兼容）
     * @deprecated 使用 emitAgentScope 代替
     */
    @Deprecated
    public void emit(Long runId, String eventName, Object data) {
        try {
            String json = om.writeValueAsString(data);
            for (SseEmitter emitter : emitters.getOrDefault(runId, List.of())) {
                try {
                    emitter.send(SseEmitter.event().name(eventName).data(json));
                } catch (IOException ex) {
                    emitter.completeWithError(ex);
                }
            }
            bufferEvent(runId, eventName + ":" + json);
            log.debug("[SSE] emit runId={} name={}", runId, eventName);
        } catch (Exception e) {
            log.warn("[SSE] emit failed: {}", e.getMessage());
        }
    }

    /**
     * 发射文本块流式事件（AgentScope 格式）
     */
    public void emitTextDelta(Long runId, String replyId, String blockId, String delta) {
        emitAgentScope(runId, AgentScopeEvent.textBlockDelta(replyId, blockId, delta));
    }

    /**
     * 发射思维链流式事件（AgentScope 格式）
     */
    public void emitThinkingDelta(Long runId, String replyId, String blockId, String delta) {
        emitAgentScope(runId, AgentScopeEvent.thinkingBlockDelta(replyId, blockId, delta));
    }

    /**
     * 发射工具调用开始事件
     */
    public void emitToolCallStart(Long runId, String replyId, String toolCallId, String toolName) {
        emitAgentScope(runId, AgentScopeEvent.toolCallStart(replyId, toolCallId, toolName));
    }

    /**
     * 发射工具结果事件
     */
    public void emitToolResult(Long runId, String replyId, String toolCallId, String toolName, String state, String outputDelta) {
        if (outputDelta != null && !outputDelta.isEmpty()) {
            emitAgentScope(runId, AgentScopeEvent.toolResultTextDelta(replyId, toolCallId, outputDelta));
        }
    }

    public void emitToolResultEnd(Long runId, String replyId, String toolCallId, String state) {
        emitAgentScope(runId, AgentScopeEvent.toolResultEnd(replyId, toolCallId, state));
    }

    /**
     * 发射回复开始事件
     */
    public void emitReplyStart(Long runId, String replyId, String sessionId) {
        emitAgentScope(runId, AgentScopeEvent.replyStart(replyId, sessionId, "os-agent"));
    }

    /**
     * 发射回复结束事件
     */
    public void emitReplyEnd(Long runId, String replyId, String sessionId) {
        emitAgentScope(runId, AgentScopeEvent.replyEnd(replyId, sessionId));
    }

    /**
     * 发射模型调用事件
     */
    public void emitModelCall(Long runId, String replyId, String modelName, boolean isStart) {
        if (isStart) {
            emitAgentScope(runId, AgentScopeEvent.modelCallStart(replyId, modelName));
        } else {
            emitAgentScope(runId, AgentScopeEvent.modelCallEnd(replyId, modelName, 0, 0));
        }
    }

    /**
     * 发射需要用户确认事件
     */
    public void emitRequireConfirm(Long runId, String replyId, Object toolCalls) {
        emitAgentScope(runId, AgentScopeEvent.requireUserConfirm(replyId, toolCalls));
    }

    /**
     * 发射自定义事件（用于管线阶段变化等）
     */
    public void emitCustom(Long runId, String replyId, String eventName, Object value) {
        emitAgentScope(runId, AgentScopeEvent.custom(replyId, eventName, value));
    }

    /**
     * 发射状态变化（旧格式兼容，同时发送 AgentScope 格式）
     */
    public void emitStatus(Long runId, String status) {
        // 旧格式兼容
        emit(runId, "status", Map.of("runId", runId, "status", status));
        // AgentScope 格式
        emitCustom(runId, String.valueOf(runId), "pipeline_status", Map.of("status", status));
    }

    /**
     * 发射证据卡片事件
     */
    public void emitEvidence(Long runId, String step, String type, String summary, Object detail) {
        // 旧格式兼容
        emit(runId, "evidence", Map.of("runId", runId, "step", step, "type", type, "summary", summary, "detail", detail));
        // AgentScope 格式
        emitCustom(runId, String.valueOf(runId), "evidence", Map.of("step", step, "type", type, "summary", summary, "detail", detail));
    }

    /**
     * 发射最终回复（旧格式兼容）
     */
    public void emitFinal(Long runId, String status, String answer) {
        emit(runId, "final", Map.of("runId", runId, "status", status, "answer", answer));
    }

    /**
     * 发射审批请求
     */
    public void emitApproval(Long runId, Long approvalId) {
        emit(runId, "approval", Map.of("approvalId", approvalId, "status", "PENDING"));
    }

    /**
     * 清除指定 runId 的所有 emitter
     */
    public void completeAll(Long runId) {
        List<SseEmitter> list = emitters.remove(runId);
        if (list != null) {
            for (SseEmitter emitter : list) {
                try {
                    emitter.complete();
                } catch (Exception ignored) {}
            }
        }
        eventBuffer.remove(runId);
    }

    private void removeEmitter(Long runId, SseEmitter emitter) {
        List<SseEmitter> list = emitters.get(runId);
        if (list != null) {
            list.remove(emitter);
            if (list.isEmpty()) {
                emitters.remove(runId);
            }
        }
    }

    private void bufferEvent(Long runId, String event) {
        List<String> buf = eventBuffer.computeIfAbsent(runId, k -> new CopyOnWriteArrayList<>());

        // 保持 buffer 大小限制（先检查再移除）
        if (buf.size() >= MAX_BUFFER_SIZE) {
            buf.remove(0);
        }

        buf.add(event);
    }
}
