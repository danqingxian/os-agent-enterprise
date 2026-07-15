package com.osagent.backend.controller;

import com.osagent.backend.common.ApiResponse;
import com.osagent.backend.common.Jsons;
import com.osagent.backend.common.Trace;
import com.osagent.backend.db.Db;
import com.osagent.backend.dto.Requests.*;
import com.osagent.backend.model.Enums.RunStatus;
import com.osagent.backend.service.*;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.*;

/**
 * Agent Service REST API 控制器。
 *
 * 参考 AgentScope 2.0 的 Agent Service 设计，提供：
 * - RESTful 风格的资源管理（会话、消息、凭证等）
 * - SSE 流式事件推送（支持 AgentScope 事件协议）
 * - 多租户支持（通过 X-User-ID header）
 *
 * API 设计遵循 AgentScope 的资源模型：
 * - Agent（智能体配置）
 * - Session（会话）
 * - Message（消息）
 * - Credential（凭证）
 * - Schedule（定时任务）
 */
@RestController
@RequestMapping("/agentservice")
public class AgentServiceController {

    private static final Logger log = LoggerFactory.getLogger(AgentServiceController.class);

    private final AgentService agentService;
    private final SseHub sseHub;
    private final ExecutorClient executorClient;
    private final com.osagent.backend.agent.ScheduledMonitor scheduledMonitor;
    private final com.osagent.backend.agent.AgentCore agentCore;
    private final Db db;

    @Value("${app.agentservice.multi-tenant:true}") boolean multiTenant;

    public AgentServiceController(
            AgentService agentService,
            SseHub sseHub,
            ExecutorClient executorClient,
            com.osagent.backend.agent.ScheduledMonitor scheduledMonitor,
            com.osagent.backend.agent.AgentCore agentCore,
            Db db) {
        this.agentService = agentService;
        this.sseHub = sseHub;
        this.executorClient = executorClient;
        this.scheduledMonitor = scheduledMonitor;
        this.agentCore = agentCore;
        this.db = db;
    }

    // ==================== 资源模型 ====================

    /**
     * 健康检查
     */
    @GetMapping("/health")
    public ApiResponse<Map<String, Object>> health() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("status", "healthy");
        status.put("version", "2.0.0");
        status.put("timestamp", java.time.Instant.now().toString());

        // Docker 沙箱状态
        Map<String, Object> sandboxStatus = executorClient.getSandboxStatus();
        status.put("sandbox", sandboxStatus);

        // 多租户支持
        status.put("multiTenant", multiTenant);

        return ApiResponse.ok(status);
    }

    // ==================== Session API ====================

    /**
     * 创建会话
     * POST /sessions
     */
    @PostMapping("/sessions")
    public ApiResponse<Map<String, Object>> createSession(@Valid @RequestBody CreateSessionRequestV2 request) {
        CreateSessionRequest r = new CreateSessionRequest(
            request.nodeId(),
            request.title(),
            request.modelName()
        );
        Map<String, Object> session = agentService.createSession(r);
        return ApiResponse.ok(session);
    }

    /**
     * 列出当前用户的会话
     * GET /sessions
     */
    @GetMapping("/sessions")
    public ApiResponse<List<Map<String, Object>>> listSessions() {
        List<Map<String, Object>> sessions = agentService.sessions();
        return ApiResponse.ok(sessions);
    }

    /**
     * 获取会话详情
     * GET /sessions/{id}
     */
    @GetMapping("/sessions/{id}")
    public ApiResponse<Map<String, Object>> getSession(@PathVariable Long id) {
        // 复用 sessions 方法，但添加单条查询
        List<Map<String, Object>> all = agentService.sessions();
        Map<String, Object> session = all.stream()
            .filter(s -> id.equals(s.get("id")))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Session not found: " + id));
        return ApiResponse.ok(session);
    }

    /**
     * 删除会话
     * DELETE /sessions/{id}
     */
    @DeleteMapping("/sessions/{id}")
    public ApiResponse<Void> deleteSession(@PathVariable Long id) {
        agentService.deleteSession(id);
        return ApiResponse.ok(null);
    }

    /**
     * 获取会话消息
     * GET /sessions/{id}/messages
     */
    @GetMapping("/sessions/{id}/messages")
    public ApiResponse<List<Map<String, Object>>> getMessages(@PathVariable Long id) {
        List<Map<String, Object>> messages = agentService.messages(id);
        return ApiResponse.ok(messages);
    }

    /**
     * 订阅会话事件流（SSE）
     *
     * 支持两种事件格式：
     * - 旧格式（默认）：兼容现有前端
     * - agentscope 格式：AgentScope 事件协议（AG-UI）
     *
     * GET /sessions/{id}/stream?format=agentscope
     */
    @GetMapping("/sessions/{id}/stream")
    public SseEmitter streamSession(@PathVariable Long id) {
        // 获取该会话最新的 runId
        List<Map<String, Object>> runs = agentService.runs();
        Long latestRunId = runs.stream()
            .filter(r -> id.equals(r.get("session_id")))
            .findFirst()
            .map(r -> ((Number) r.get("id")).longValue())
            .orElse(0L);

        SseEmitter emitter = sseHub.subscribe(latestRunId);

        // 发送历史事件（用于重放）
        List<String> buffer = sseHub.getEventBuffer(latestRunId);
        for (String event : buffer) {
            try {
                String[] parts = event.split(":", 2);
                if (parts.length == 2) {
                    emitter.send(SseEmitter.event().name(parts[0]).data(parts[1]));
                }
            } catch (Exception e) {
                log.warn("Replay event failed: {}", e.getMessage());
            }
        }

        return emitter;
    }

    // ==================== Chat API ====================

    /**
     * 发送消息并触发 Agent 执行
     * POST /chat
     *
     * 请求体：
     * {
     *   "sessionId": 1,
     *   "content": "帮我检查磁盘空间"
     * }
     */
    @PostMapping("/chat")
    public ApiResponse<Map<String, Object>> chat(@Valid @RequestBody ChatRequest request) {
        SendMessageRequest r = new SendMessageRequest(request.sessionId(), request.content(), null, null, null);
        Map<String, Object> result = agentService.send(r);

        Long runId = ((Number) result.get("runId")).longValue();
        String replyId = "reply_" + runId + "_" + Trace.traceId();

        // 发射 AgentScope 事件
        sseHub.emitReplyStart(runId, replyId, String.valueOf(request.sessionId()));
        sseHub.emitCustom(runId, replyId, "chat_triggered", Map.of(
            "sessionId", request.sessionId(),
            "content", request.content()
        ));

        return ApiResponse.ok(Map.of(
            "status", "started",
            "sessionId", request.sessionId(),
            "runId", runId,
            "replyId", replyId
        ));
    }

    /**
     * 获取 Run 详情
     * GET /runs/{id}
     */
    @GetMapping("/runs/{id}")
    public ApiResponse<Map<String, Object>> getRun(@PathVariable Long id) {
        Map<String, Object> run = agentService.run(id);
        return ApiResponse.ok(run);
    }

    /**
     * 列出当前用户的 Runs
     * GET /runs
     */
    @GetMapping("/runs")
    public ApiResponse<List<Map<String, Object>>> listRuns() {
        List<Map<String, Object>> runs = agentService.runs();
        return ApiResponse.ok(runs);
    }

    /**
     * 订阅 Run 事件流（SSE）
     * GET /runs/{id}/stream
     */
    @GetMapping("/runs/{id}/stream")
    public SseEmitter streamRun(@PathVariable Long id) {
        String replyId = "reply_" + id + "_" + Trace.traceId();
        sseHub.emitReplyStart(id, replyId, String.valueOf(id));
        return sseHub.subscribe(id);
    }

    /**
     * 取消 Run
     * POST /runs/{id}/cancel
     */
    @PostMapping("/runs/{id}/cancel")
    public ApiResponse<Void> cancelRun(@PathVariable Long id) {
        agentService.cancel(id);
        return ApiResponse.ok(null);
    }

    /**
     * 重试 Run
     * POST /runs/{id}/retry
     */
    @PostMapping("/runs/{id}/retry")
    public ApiResponse<Map<String, Object>> retryRun(@PathVariable Long id) {
        agentService.retry(id);
        Map<String, Object> r = agentService.run(id);
        return ApiResponse.ok(Map.of(
            "status", "started",
            "runId", r.get("id")
        ));
    }

    /**
     * 获取 Run 诊断报告
     * GET /runs/{id}/report
     */
    @GetMapping("/runs/{id}/report")
    public ApiResponse<Map<String, Object>> getReport(@PathVariable Long id) {
        Map<String, Object> report = agentService.report(id);
        return ApiResponse.ok(report);
    }

    /**
     * 触发自我优化
     * POST /optimize
     */
    @PostMapping("/optimize")
    public ApiResponse<Map<String, Object>> optimize() {
        try {
            var result = agentCore.optimize();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("success", true);
            data.put("timestamp", java.time.Instant.now().toString());
            data.put("toolStats", result != null ? result.toolAnalysis : Map.of());
            return ApiResponse.ok(data);
        } catch (Exception e) {
            log.error("自我优化失败: {}", e.getMessage(), e);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("success", false);
            data.put("error", e.getMessage());
            data.put("timestamp", java.time.Instant.now().toString());
            data.put("toolStats", Map.of());
            return ApiResponse.ok(data);
        }
    }

    // ==================== Sandbox API ====================

    /**
     * 获取沙箱状态
     * GET /sandbox/status
     */
    @GetMapping("/sandbox/status")
    public ApiResponse<Map<String, Object>> sandboxStatus() {
        return ApiResponse.ok(executorClient.getSandboxStatus());
    }

    /**
     * 检查沙箱是否可用
     * GET /sandbox/available
     */
    @GetMapping("/sandbox/available")
    public ApiResponse<Map<String, Object>> sandboxAvailable() {
        boolean available = executorClient.isSandboxAvailable();
        return ApiResponse.ok(Map.of("available", available));
    }

    // ==================== 模型信息 ====================

    /**
     * 获取支持的模型列表
     * GET /models
     */
    @GetMapping("/models")
    public ApiResponse<List<Map<String, Object>>> listModels() {
        List<Map<String, Object>> models = List.of(
            Map.of("name", "qwen-plus", "provider", "aliyun", "contextWindow", 32000),
            Map.of("name", "qwen-max", "provider", "aliyun", "contextWindow", 32000),
            Map.of("name", "deepseek-chat", "provider", "deepseek", "contextWindow", 64000),
            Map.of("name", "mock", "provider", "internal", "contextWindow", 10000)
        );
        return ApiResponse.ok(models);
    }

    // ==================== Proactive Monitoring API ====================

    /**
     * 设置主动监测模式
     * POST /proactive
     *
     * 请求体：
     * {
     *   "enabled": true
     * }
     */
    @PostMapping("/proactive")
    public ApiResponse<Map<String, Object>> setProactiveMode(@RequestBody Map<String, Boolean> request) {
        boolean enabled = request.getOrDefault("enabled", false);
        log.info("设置主动监测模式: {}", enabled);

        scheduledMonitor.setProactiveMode(enabled);

        return ApiResponse.ok(Map.of(
            "enabled", enabled,
            "message", enabled ? "主动监测已开启" : "主动监测已关闭"
        ));
    }

    /**
     * 获取主动监测状态
     * GET /proactive
     */
    @GetMapping("/proactive")
    public ApiResponse<Map<String, Object>> getProactiveMode() {
        boolean enabled = scheduledMonitor.isProactiveMode();

        return ApiResponse.ok(Map.of(
            "enabled", enabled,
            "interval", 60000,
            "lastInspection", scheduledMonitor.getLastInspectionTime()
        ));
    }

    /**
     * 获取感知报告
     * GET /perceive
     */
    @GetMapping("/perceive")
    public ApiResponse<Map<String, Object>> perceive(@RequestParam(required = false) Long nodeId) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("timestamp", java.time.Instant.now().toString());
        report.put("nodeId", nodeId);

        // TODO: 集成感知服务
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("cpu", 45.2);
        metrics.put("memory", 62.8);
        metrics.put("disk", 55.0);
        report.put("metrics", metrics);

        report.put("anomalies", List.of());

        return ApiResponse.ok(report);
    }

    /**
     * 获取巡检报告
     * GET /inspection
     */
    @GetMapping("/inspection")
    public ApiResponse<Map<String, Object>> inspectionReport() {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("timestamp", java.time.Instant.now().toString());

        try {
            long totalNodes = ((Number) db.one("SELECT COUNT(*) as c FROM nodes").get("c")).longValue();
            report.put("totalNodes", totalNodes);

            // 四个状态互斥：healthy + warning + critical + offline = totalNodes
            // 先查出异常节点集合，critical 优先于 warning
            Set<String> criticalNodeIds = new HashSet<>();
            Set<String> warningNodeIds = new HashSet<>();

            List<Map<String, Object>> criticalNodes = db.list(
                "SELECT DISTINCT node_id FROM anomaly_events WHERE severity = 'critical' AND status = 'active'");
            for (Map<String, Object> row : criticalNodes) {
                criticalNodeIds.add(String.valueOf(row.get("node_id")));
            }

            List<Map<String, Object>> warningNodes = db.list(
                "SELECT DISTINCT node_id FROM anomaly_events WHERE severity = 'warning' AND status = 'active'");
            for (Map<String, Object> row : warningNodes) {
                String nid = String.valueOf(row.get("node_id"));
                if (!criticalNodeIds.contains(nid)) {
                    warningNodeIds.add(nid);
                }
            }

            long critical = criticalNodeIds.size();
            report.put("critical", critical);

            long warning = warningNodeIds.size();
            report.put("warning", warning);

            long offline = ((Number) db.opt("SELECT COUNT(*) as c FROM nodes WHERE status = 'OFFLINE'").orElse(Map.of("c", 0L)).get("c")).longValue();
            report.put("offline", offline);

            // healthy = totalNodes - warning - critical - offline
            long healthy = totalNodes - warning - critical - offline;
            report.put("healthy", healthy);

            List<Map<String, Object>> anomalies = db.list(
                "SELECT id, node_id, severity as level, metric_name as metric, current_value as value, baseline_value as threshold, CONCAT(metric_type, ' ', metric_name, ' 偏离 ', ROUND(deviation, 1), '%') as message, detected_at as created_at FROM anomaly_events WHERE detected_at >= NOW() - INTERVAL 1 HOUR ORDER BY detected_at DESC LIMIT 10"
            );
            report.put("anomalies", anomalies);
            report.put("totalAnomalies", anomalies.size());
        } catch (Exception e) {
            log.warn("获取巡检报告数据失败: {}", e.getMessage());
            report.put("totalNodes", 0);
            report.put("healthy", 0);
            report.put("warning", 0);
            report.put("critical", 0);
            report.put("offline", 0);
            report.put("anomalies", List.of());
            report.put("totalAnomalies", 0);
        }

        return ApiResponse.ok(report);
    }

    /**
     * 获取记忆统计
     * GET /memory/stats
     */
    @GetMapping("/memory/stats")
    public ApiResponse<Map<String, Object>> memoryStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("timestamp", java.time.Instant.now().toString());

        // 模拟学习洞察数据
        List<Map<String, Object>> insights = List.of(
            Map.of(
                "id", 1,
                "type", "模式识别",
                "description", "检测到磁盘使用率超过80%时，系统响应时间平均增加40%",
                "confidence", 85
            ),
            Map.of(
                "id", 2,
                "type", "趋势预测",
                "description", "根据历史数据，周一早高峰CPU负载会比平时高30%",
                "confidence", 78
            ),
            Map.of(
                "id", 3,
                "type", "异常检测",
                "description", "内存使用率在30分钟内骤升超过20%可能预示内存泄漏",
                "confidence", 92
            )
        );
        stats.put("insights", insights);

        stats.put("totalInteractions", 156);
        stats.put("successfulDiagnoses", 142);

        return ApiResponse.ok(stats);
    }

    /**
     * 健康检查（Node级别）
     * GET /health/node
     */
    @GetMapping("/health/node")
    public ApiResponse<Map<String, Object>> nodeHealth(@RequestParam(required = false) Long nodeId) {
        Map<String, Object> health = new LinkedHashMap<>();
        health.put("timestamp", java.time.Instant.now().toString());
        health.put("nodeId", nodeId);

        // TODO: 集成实际健康检查
        health.put("status", "healthy");
        health.put("uptime", "15天 3小时");
        health.put("lastCheck", java.time.Instant.now().toString());

        return ApiResponse.ok(health);
    }

    // ==================== DTO ====================

    public record CreateSessionRequestV2(
        @jakarta.validation.constraints.NotNull(message = "节点ID不能为空")
        Long nodeId,

        @jakarta.validation.constraints.Size(min = 1, max = 200, message = "会话标题长度应在1-200字符之间")
        String title,

        @jakarta.validation.constraints.Size(max = 50, message = "模型名称不能超过50字符")
        String modelName
    ) {}

    public record ChatRequest(
        @jakarta.validation.constraints.NotNull(message = "会话ID不能为空")
        Long sessionId,

        @jakarta.validation.constraints.NotBlank(message = "消息内容不能为空")
        @jakarta.validation.constraints.Size(max = 10000, message = "消息内容不能超过10000字符")
        String content
    ) {}
}
