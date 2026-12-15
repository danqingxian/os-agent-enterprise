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
import org.springframework.security.access.prepost.PreAuthorize;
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
    private final com.osagent.backend.agent.PerceptionService perceptionService;
    private final com.osagent.backend.agent.LongTermMemory longTermMemory;
    private final Db db;
    private final ModelConfigService modelConfigService;

    @Value("${app.agentservice.multi-tenant:true}") boolean multiTenant;

    public AgentServiceController(
            AgentService agentService,
            SseHub sseHub,
            ExecutorClient executorClient,
            com.osagent.backend.agent.ScheduledMonitor scheduledMonitor,
            com.osagent.backend.agent.AgentCore agentCore,
            com.osagent.backend.agent.PerceptionService perceptionService,
            com.osagent.backend.agent.LongTermMemory longTermMemory,
            Db db,
            ModelConfigService modelConfigService) {
        this.agentService = agentService;
        this.sseHub = sseHub;
        this.executorClient = executorClient;
        this.scheduledMonitor = scheduledMonitor;
        this.agentCore = agentCore;
        this.perceptionService = perceptionService;
        this.longTermMemory = longTermMemory;
        this.db = db;
        this.modelConfigService = modelConfigService;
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

    /**
     * 智能体实时状态：感知 / 决策 / 记忆
     * GET /agentservice/agent-status
     */
    @GetMapping("/agent-status")
    public ApiResponse<Map<String, Object>> agentStatus() {
        Map<String, Object> result = new LinkedHashMap<>();

        // --- 感知状态 ---
        String perception;
        boolean proactive = scheduledMonitor.isProactiveMode();
        long lastCollect = perceptionService.getLastCollectTime();
        if (!proactive) {
            perception = "idle";
        } else {
            long now = System.currentTimeMillis();
            if (lastCollect > 0 && (now - lastCollect) < 90_000) {
                perception = "scanning";
            } else {
                perception = "idle";
            }
        }

        // --- 决策状态 ---
        int activeRuns = 0;
        try {
            activeRuns = ((Number) db.one(
                "SELECT COUNT(*) as cnt FROM agent_runs WHERE status IN ('EXECUTING','PLANNING','SAFETY_CHECKING')")
                .get("cnt")).intValue();
        } catch (Exception ignored) { /* table may not exist */ }
        String decision = activeRuns > 0 ? "executing" : "ready";

        // --- 记忆状态 ---
        String memory;
        Map<String, Object> memStats;
        try {
            memStats = longTermMemory.getStats();
            long hits = ((Number) memStats.get("patternHits")).longValue();
            long misses = ((Number) memStats.get("patternMisses")).longValue();
            if (hits + misses > 0) {
                memory = "learning";
            } else {
                memory = "idle";
            }
        } catch (Exception e) {
            memStats = Map.of("hotPatterns", 0, "toolWeights", 0, "patternHits", 0, "patternMisses", 0, "hitRate", 0.0);
            memory = "idle";
        }

        // --- 整体健康状态 ---
        String health;
        int anomalyCount = 0;
        try {
            var allHealth = perceptionService.getAllHealth();
            int critical = 0, warning = 0;
            for (var h : allHealth.values()) {
                if ("CRITICAL".equals(h.status())) critical++;
                else if ("WARNING".equals(h.status())) warning++;
            }
            anomalyCount = critical + warning;
            if (critical > 0) health = "critical";
            else if (warning > 0) health = "warning";
            else health = "healthy";
        } catch (Exception e) {
            health = "healthy";
        }

        result.put("perception", perception);
        result.put("decision", decision);
        result.put("memory", memory);
        result.put("health", health);
        result.put("anomalyCount", anomalyCount);
        result.put("activeRuns", activeRuns);
        result.put("lastInspection", lastCollect);
        result.put("memoryStats", memStats);

        return ApiResponse.ok(result);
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
        // retry 会按原 run 的模式创建新 run，返回新 runId 供前端订阅 SSE
        Long newRunId = agentService.retry(id);
        return ApiResponse.ok(Map.of(
            "status", "started",
            "runId", newRunId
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
        Map<String, Object> raw = executorClient.getSandboxStatus();
        String mode = String.valueOf(raw.getOrDefault("sandboxMode", "local"));
        // 映射为前端期望的字段
        return ApiResponse.ok(Map.of(
            "status", "docker".equals(mode) ? "running" : "local",
            "containers", "docker".equals(mode) ? 1 : 0,
            "memory", "256MB / 0.5 CPU",
            "mode", mode,
            "dockerAvailable", raw.getOrDefault("dockerAvailable", false),
            "timeout", raw.getOrDefault("timeout", 30)
        ));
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
     * 获取模型列表（数据库 model_configs，内置默认模型优先）
     * GET /models
     */
    @GetMapping("/models")
    public ApiResponse<List<Map<String, Object>>> listModels() {
        return ApiResponse.ok(modelConfigService.listModels());
    }

    /**
     * 添加自定义模型（存数据库）
     * POST /models
     */
    @PreAuthorize("hasAuthority('settings:manage')")
    @PostMapping("/models")
    public ApiResponse<Map<String, Object>> addModel(@RequestBody @Valid AddModelRequest req) {
        Long id = modelConfigService.add(req.name(), req.provider(), req.baseUrl(), req.apiKey(), req.contextWindow());
        return ApiResponse.ok(Map.of("id", id, "message", "模型已添加"));
    }

    /**
     * 更新模型配置（内置模型可改接口/密钥）
     * PUT /models/{id}
     */
    @PreAuthorize("hasAuthority('settings:manage')")
    @PutMapping("/models/{id}")
    public ApiResponse<Map<String, Object>> updateModel(@PathVariable Long id, @RequestBody UpdateModelRequest req) {
        modelConfigService.update(id, req.provider(), req.baseUrl(), req.apiKey(), req.contextWindow(), req.enabled());
        return ApiResponse.ok(Map.of("id", id, "message", "模型已更新"));
    }

    /**
     * 删除自定义模型（内置默认模型不可删除）
     * DELETE /models/{id}
     */
    @PreAuthorize("hasAuthority('settings:manage')")
    @DeleteMapping("/models/{id}")
    public ApiResponse<Map<String, Object>> deleteModel(@PathVariable Long id) {
        modelConfigService.remove(id);
        return ApiResponse.ok(Map.of("id", id, "message", "模型已删除"));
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
                "SELECT a.id, a.node_id, a.severity as level, a.metric_name as metric, " +
                "a.current_value as value, a.baseline_value as threshold, " +
                "CONCAT(a.metric_type, ' ', a.metric_name) as message, " +
                "ROUND(a.deviation, 1) as deviation, " +
                "a.detected_at as created_at " +
                "FROM anomaly_events a " +
                "INNER JOIN ( " +
                "  SELECT metric_name, MAX(detected_at) as max_time " +
                "  FROM anomaly_events " +
                "  WHERE detected_at >= NOW() - INTERVAL 1 HOUR " +
                "  GROUP BY metric_name " +
                ") b ON a.metric_name = b.metric_name AND a.detected_at = b.max_time " +
                "WHERE a.detected_at >= NOW() - INTERVAL 1 HOUR " +
                "ORDER BY a.detected_at DESC LIMIT 20"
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
     * 学习洞察基于真实积累数据动态生成（learning_memory / metrics_history / execution_records / agent_runs）
     */
    @GetMapping("/memory/stats")
    public ApiResponse<Map<String, Object>> memoryStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("timestamp", java.time.Instant.now().toString());

        List<Map<String, Object>> insights = new ArrayList<>();
        insights.add(patternRecognitionInsight());
        insights.add(trendForecastInsight());
        insights.add(anomalyDetectionInsight());
        stats.put("insights", insights);

        // 真实累计：运行总数与成功诊断数
        try {
            int total = ((Number) db.one("SELECT COUNT(*) AS c FROM agent_runs").get("c")).intValue();
            int ok = ((Number) db.one("SELECT COUNT(*) AS c FROM agent_runs WHERE status='SUCCESS'").get("c")).intValue();
            stats.put("totalInteractions", total);
            stats.put("successfulDiagnoses", ok);
        } catch (Exception e) {
            stats.put("totalInteractions", 0);
            stats.put("successfulDiagnoses", 0);
        }
        return ApiResponse.ok(stats);
    }

    /** 构造一条洞察 */
    private Map<String, Object> insight(int id, String type, String desc, int confidence) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("type", type);
        m.put("description", desc);
        m.put("confidence", confidence);
        return m;
    }

    /** 模式识别：取 learning_memory 中命中/成功次数最多的诊断模式 */
    private Map<String, Object> patternRecognitionInsight() {
        try {
            Map<String, Object> row = db.one(
                "SELECT sample_question, success_count, hit_count, success_rate " +
                "FROM learning_memory ORDER BY success_count DESC, hit_count DESC LIMIT 1");
            String question = String.valueOf(row.getOrDefault("sample_question", ""));
            int successCount = ((Number) row.getOrDefault("success_count", 0)).intValue();
            int hitCount = ((Number) row.getOrDefault("hit_count", 0)).intValue();
            double rate = ((Number) row.getOrDefault("success_rate", 0.5)).doubleValue();
            if (hitCount > 0 && !question.isBlank() && !"null".equals(question)) {
                String q = question.length() > 24 ? question.substring(0, 24) + "..." : question;
                String desc = "高频诊断模式：\"" + q + "\"，累计命中 " + hitCount + " 次，成功 " + successCount + " 次，成功率 " + Math.round(rate * 100) + "%";
                return insight(1, "模式识别", desc, Math.min(95, Math.max(60, (int) Math.round(rate * 100))));
            }
        } catch (Exception ignored) { /* 表空或无数据 */ }
        return insight(1, "模式识别", "暂无积累的诊断模式，完成更多诊断后系统会自动归纳高频模式", 0);
    }

    /** 趋势预测：按 星期+小时 聚合 load 指标，找出周期性高峰时段 */
    private Map<String, Object> trendForecastInsight() {
        try {
            var overallOpt = db.opt("SELECT AVG(CAST(JSON_EXTRACT(metric_data,'$.load1') AS DOUBLE)) AS v FROM metrics_history WHERE metric_type='load'");
            if (overallOpt.isEmpty()) return insight(2, "趋势预测", "暂无足够的指标历史数据，待持续采集后可预测负载高峰时段", 0);
            double overall = ((Number) overallOpt.get().getOrDefault("v", 0)).doubleValue();
            if (overall <= 0) return insight(2, "趋势预测", "暂无足够的指标历史数据，待持续采集后可预测负载高峰时段", 0);

            List<Map<String, Object>> rows = db.list(
                "SELECT DAYOFWEEK(collected_at) AS dow, HOUR(collected_at) AS hh, " +
                "AVG(CAST(JSON_EXTRACT(metric_data,'$.load1') AS DOUBLE)) AS v, COUNT(*) AS n " +
                "FROM metrics_history WHERE metric_type='load' GROUP BY dow, hh ORDER BY v DESC LIMIT 1");
            if (rows.isEmpty()) return insight(2, "趋势预测", "暂无足够的指标历史数据，待持续采集后可预测负载高峰时段", 0);

            Map<String, Object> peak = rows.get(0);
            double pv = ((Number) peak.getOrDefault("v", 0)).doubleValue();
            int n = ((Number) peak.getOrDefault("n", 0)).intValue();
            if (pv <= overall * 1.1 || n < 5) return insight(2, "趋势预测", "负载水平整体平稳，暂无明显周期性高峰", 60);

            int pct = (int) Math.round((pv - overall) / overall * 100);
            int dow = ((Number) peak.get("dow")).intValue();
            int hh = ((Number) peak.get("hh")).intValue();
            String[] week = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
            String day = dow >= 1 && dow <= 7 ? week[dow - 1] : "周" + dow;
            String desc = "历史数据表明，" + day + " " + String.format("%02d:00", hh) + " 前后负载均值比整体高约 " + pct + "%";
            return insight(2, "趋势预测", desc, Math.min(92, 55 + pct));
        } catch (Exception ignored) { /* 表不存在或列缺失 */ }
        return insight(2, "趋势预测", "暂无足够的指标历史数据，待持续采集后可预测负载高峰时段", 0);
    }

    /** 异常检测：优先检测内存使用率骤升（泄漏风险），否则统计工具执行失败率 */
    private Map<String, Object> anomalyDetectionInsight() {
        try {
            List<Map<String, Object>> rows = db.list(
                "SELECT collected_at, CAST(JSON_EXTRACT(metric_data,'$.usage') AS DOUBLE) AS v " +
                "FROM metrics_history WHERE metric_type='memory' ORDER BY collected_at DESC LIMIT 30");
            if (rows.size() >= 2) {
                Collections.reverse(rows); // 升序后计算相邻增量
                double maxDelta = 0;
                String window = "短时间内";
                for (int i = 1; i < rows.size(); i++) {
                    double v1 = ((Number) rows.get(i - 1).getOrDefault("v", 0)).doubleValue();
                    double v2 = ((Number) rows.get(i).getOrDefault("v", 0)).doubleValue();
                    double delta = v2 - v1;
                    if (delta > maxDelta) {
                        maxDelta = delta;
                        try {
                            java.sql.Timestamp t1 = (java.sql.Timestamp) rows.get(i - 1).get("collected_at");
                            java.sql.Timestamp t2 = (java.sql.Timestamp) rows.get(i).get("collected_at");
                            long mins = Math.abs((t2.getTime() - t1.getTime()) / 60000);
                            window = mins <= 1 ? "短时间内" : mins + "分钟内";
                        } catch (Exception ignored) {}
                    }
                }
                if (maxDelta >= 20) {
                    String desc = "内存使用率在" + window + "骤升 " + Math.round(maxDelta) + "%，可能预示内存泄漏风险";
                    return insight(3, "异常检测", desc, Math.min(95, 70 + (int) Math.round(maxDelta)));
                }
            }
        } catch (Exception ignored) { /* 无内存历史 */ }
        return executionFailureInsight();
    }

    /** 工具执行失败统计（异常检测兜底） */
    private Map<String, Object> executionFailureInsight() {
        try {
            List<Map<String, Object>> rows = db.list(
                "SELECT tool_name, COUNT(*) AS total, SUM(CASE WHEN success THEN 1 ELSE 0 END) AS ok " +
                "FROM execution_records GROUP BY tool_name ORDER BY (total - ok) DESC, total DESC LIMIT 1");
            if (rows.isEmpty()) return insight(3, "异常检测", "暂无工具执行记录，持续运行后会自动监测异常", 0);
            Map<String, Object> row = rows.get(0);
            long total = ((Number) row.getOrDefault("total", 0)).longValue();
            long ok = ((Number) row.getOrDefault("ok", 0)).longValue();
            long failed = total - ok;
            if (failed > 0) {
                int rate = (int) Math.round(failed * 100.0 / total);
                String desc = "工具 \"" + row.get("tool_name") + "\" 累计执行 " + total + " 次，失败 " + failed + " 次，失败率 " + rate + "%";
                return insight(3, "异常检测", desc, Math.min(90, 55 + rate));
            }
            return insight(3, "异常检测", "最近工具执行均成功，系统运行稳定，未发现异常", 70);
        } catch (Exception ignored) {
            return insight(3, "异常检测", "暂无足够数据生成异常检测洞察", 0);
        }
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
