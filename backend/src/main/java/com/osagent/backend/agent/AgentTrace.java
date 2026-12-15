package com.osagent.backend.agent;

import com.osagent.backend.db.Db;
import com.osagent.backend.common.Jsons;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class AgentTrace {

    private static final Logger log = LoggerFactory.getLogger(AgentTrace.class);

    private final Db db;

    /** 活跃追踪：traceId → 步骤列表 */
    private final ConcurrentHashMap<String, TraceSpan> activeTraces = new ConcurrentHashMap<>();

    public AgentTrace(Db db) {
        this.db = db;
    }

    /** 开始一次追踪 */
    public String beginTrace(Long runId, Long sessionId, String userInput) {
        String traceId = UUID.randomUUID().toString().substring(0, 8);
        TraceSpan span = new TraceSpan();
        span.traceId = traceId;
        span.runId = runId;
        span.sessionId = sessionId;
        span.userInput = userInput;
        span.startTime = System.currentTimeMillis();
        span.steps = new ArrayList<>();
        activeTraces.put(traceId, span);

        log.info("[TRACE:{}] 追踪开始 runId={}", traceId, runId);
        persistSpan(span, "STARTED", "开始执行");
        return traceId;
    }

    /** 记录推理步骤 */
    public void recordReason(String traceId, int iteration, String action, String toolName, String reason, double confidence) {
        TraceSpan span = activeTraces.get(traceId);
        if (span == null) return;
        TraceStep step = new TraceStep();
        step.iteration = iteration;
        step.phase = "REASON";
        step.action = action;
        step.toolName = toolName;
        step.reason = reason;
        step.confidence = confidence;
        step.timestamp = System.currentTimeMillis();
        span.steps.add(step);
        log.info("[TRACE:{}] 第{}轮 推理: action={} tool={} confidence={} reason={}",
            traceId, iteration, action, toolName, String.format("%.2f", confidence), reason);
    }

    /** 记录行动步骤 */
    public void recordAct(String traceId, int iteration, String toolName, boolean success, long durationMs, String summary) {
        TraceSpan span = activeTraces.get(traceId);
        if (span == null) return;
        TraceStep step = new TraceStep();
        step.iteration = iteration;
        step.phase = "ACT";
        step.toolName = toolName;
        step.success = success;
        step.durationMs = durationMs;
        step.outputSummary = summary.length() > 200 ? summary.substring(0, 200) : summary;
        step.timestamp = System.currentTimeMillis();
        span.steps.add(step);
        log.info("[TRACE:{}] 第{}轮 行动: tool={} success={} duration={}ms output={}",
            traceId, iteration, toolName, success, durationMs, step.outputSummary);
    }

    /** 记录观察步骤 */
    public void recordObserve(String traceId, int iteration, boolean useful, double goalProgress, String analysis) {
        TraceSpan span = activeTraces.get(traceId);
        if (span == null) return;
        TraceStep step = new TraceStep();
        step.iteration = iteration;
        step.phase = "OBSERVE";
        step.success = useful;
        step.goalProgress = goalProgress;
        step.reason = analysis.length() > 100 ? analysis.substring(0, 100) : analysis;
        step.timestamp = System.currentTimeMillis();
        span.steps.add(step);
        log.info("[TRACE:{}] 第{}轮 观察: useful={} progress={}% analysis={}",
            traceId, iteration, useful, String.format("%.0f", goalProgress * 100), step.reason);
    }

    /** 记录决策步骤 */
    public void recordDecide(String traceId, int iteration, String decision, String reason) {
        TraceSpan span = activeTraces.get(traceId);
        if (span == null) return;
        TraceStep step = new TraceStep();
        step.iteration = iteration;
        step.phase = "DECIDE";
        step.action = decision;
        step.reason = reason;
        step.timestamp = System.currentTimeMillis();
        span.steps.add(step);
        log.info("[TRACE:{}] 第{}轮 决策: {} reason={}", traceId, iteration, decision, reason);
    }

    /** 结束追踪 */
    public void endTrace(String traceId, boolean success, String finalAnswer) {
        TraceSpan span = activeTraces.remove(traceId);
        if (span == null) return;
        span.endTime = System.currentTimeMillis();
        span.success = success;
        span.finalAnswer = finalAnswer;

        long totalMs = span.endTime - span.startTime;
        log.info("[TRACE:{}] 追踪结束 success={} 耗时={}ms 共{}步",
            traceId, success, totalMs, span.steps.size());

        persistSpan(span, success ? "SUCCESS" : "FAILED",
            finalAnswer.length() > 500 ? finalAnswer.substring(0, 500) : finalAnswer);
    }

    /** 获取追踪摘要 */
    public Map<String, Object> getTraceSummary(String traceId) {
        TraceSpan span = activeTraces.get(traceId);
        if (span == null) {
            try {
                var row = db.opt("SELECT * FROM agent_traces WHERE trace_id=?", traceId);
                if (row.isPresent()) {
                    var r = row.get();
                    return Map.of(
                        "traceId", traceId,
                        "runId", r.get("run_id"),
                        "steps", r.getOrDefault("steps_json", "[]"),
                        "status", r.getOrDefault("status", "UNKNOWN"),
                        "durationMs", ((java.sql.Timestamp) r.get("end_time")).getTime()
                            - ((java.sql.Timestamp) r.get("start_time")).getTime()
                    );
                }
            } catch (Exception ignored) {}
            return Map.of("error", "trace not found");
        }
        return Map.of(
            "traceId", span.traceId,
            "runId", span.runId,
            "iterations", span.steps.stream().mapToInt(s -> s.iteration).max().orElse(0),
            "totalSteps", span.steps.size(),
            "success", span.success,
            "durationMs", System.currentTimeMillis() - span.startTime
        );
    }

    private void persistSpan(TraceSpan span, String status, String summary) {
        try {
            List<Map<String, Object>> stepList = new ArrayList<>();
            for (TraceStep s : span.steps) {
                stepList.add(Map.of(
                    "iteration", s.iteration,
                    "phase", s.phase,
                    "action", s.action != null ? s.action : "",
                    "tool", s.toolName != null ? s.toolName : "",
                    "success", s.success,
                    "goalProgress", s.goalProgress,
                    "reason", s.reason != null ? s.reason : "",
                    "durationMs", s.durationMs
                ));
            }
            db.update(
                "INSERT INTO agent_traces (trace_id, run_id, session_id, user_input, steps_json, status, start_time, end_time) VALUES (?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE steps_json=VALUES(steps_json), status=VALUES(status), end_time=VALUES(end_time)",
                span.traceId, span.runId, span.sessionId,
                span.userInput.length() > 500 ? span.userInput.substring(0, 500) : span.userInput,
                Jsons.toJson(stepList), status,
                new java.sql.Timestamp(span.startTime),
                new java.sql.Timestamp(span.endTime > 0 ? span.endTime : System.currentTimeMillis())
            );
        } catch (Exception e) {
            log.warn("持久化追踪失败: {}", e.getMessage());
        }
    }

    private static class TraceSpan {
        String traceId;
        Long runId;
        Long sessionId;
        String userInput;
        long startTime;
        long endTime;
        boolean success;
        String finalAnswer;
        List<TraceStep> steps;
    }

    private static class TraceStep {
        int iteration;
        String phase;
        String action;
        String toolName;
        boolean success;
        long durationMs;
        double goalProgress;
        double confidence;
        String reason;
        String outputSummary;
        long timestamp;
    }
}
