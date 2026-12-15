package com.osagent.backend.agent;

import com.osagent.backend.db.Db;
import com.osagent.backend.common.Jsons;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 自我优化器 - 智能体的"自我进化引擎"
 *
 * 核心能力：
 * 1. 执行结果分析 - 从成功和失败中学习
 * 2. 策略调整 - 根据历史表现调整工具选择和执行策略
 * 3. 阈值自适应 - 根据环境变化自动调整异常检测阈值
 * 4. 学习效果评估 - 评估学习带来的改进
 */
@Component
public class SelfOptimizer {

    private static final Logger log = LoggerFactory.getLogger(SelfOptimizer.class);

    private final Db db;
    private final LlmGateway llm;
    private final LongTermMemory memory;
    private final AnomalyDetector anomalyDetector;
    private final DistributedTaskQueue taskQueue;

    /** 优化周期统计 */
    private final AtomicInteger optimizationCycle = new AtomicInteger(0);

    /** 工具效果统计缓存 */
    private final ConcurrentHashMap<String, ToolEffectiveness> toolStats = new ConcurrentHashMap<>();

    /** 最近优化时间 */
    private volatile long lastOptimizationTime = 0;

    /** 是否启用自动优化 */
    private volatile boolean enabled = true;

    /** 分布式调度线程 */
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

    public SelfOptimizer(Db db, LlmGateway llm, LongTermMemory memory,
            AnomalyDetector anomalyDetector, DistributedTaskQueue taskQueue) {
        this.db = db;
        this.llm = llm;
        this.memory = memory;
        this.anomalyDetector = anomalyDetector;
        this.taskQueue = taskQueue;
    }

    @PostConstruct
    public void init() {
        log.info("SelfOptimizer 分布式初始化, instanceId={}", taskQueue.instanceId());
        loadToolStats();
        // 分布式调度替代 @Scheduled
        scheduler.scheduleAtFixedRate(this::distributedPoll, 30L, 300L, TimeUnit.SECONDS);
        // 每5分钟清理僵尸任务
        scheduler.scheduleAtFixedRate(() -> taskQueue.cleanupStaleTasks(10), 60L, 300L, TimeUnit.SECONDS);
    }

    @PreDestroy
    public void destroy() {
        scheduler.shutdownNow();
        log.info("SelfOptimizer 已关闭");
    }

    // ==================== 核心优化能力 ====================

    /**
     * 记录一次执行结果 - 用于后续分析
     *
     * @param runId        运行ID
     * @param toolName     使用的工具
     * @param success      是否成功
     * @param duration     执行耗时(ms)
     * @param outputLength 输出长度
     */
    public void recordExecution(Long runId, String toolName, boolean success,
            long duration, int outputLength) {
        try {
            // 防御：空工具名（或脏值 "null"）跳过统计，避免 compute(null) NPE 与脏 key
            if (toolName == null || toolName.isBlank() || "null".equals(toolName)) {
                return;
            }

            // 更新内存统计
            toolStats.compute(toolName, (k, existing) -> {
                if (existing == null) {
                    return new ToolEffectiveness(toolName, success ? 1 : 0, 1, duration, outputLength);
                } else {
                    return new ToolEffectiveness(
                            toolName,
                            existing.successCount + (success ? 1 : 0),
                            existing.totalCount + 1,
                            (existing.avgDuration * existing.totalCount + duration) / (existing.totalCount + 1),
                            (existing.avgOutputLength * existing.totalCount + outputLength)
                                    / (existing.totalCount + 1));
                }
            });

            // 持久化
            persistExecutionRecord(runId, toolName, success, duration, outputLength);

        } catch (Exception e) {
            log.warn("记录执行结果失败: {}", e.getMessage());
        }
    }

    /**
     * 记录一次诊断结果 - 用于模式学习效果评估
     */
    public void recordDiagnosis(Long sessionId, Long runId, String userInput,
            List<String> toolsUsed, boolean solved) {
        try {
            // 记录决策日志
            long id = db.insert("""
                    INSERT INTO decision_logs (session_id, run_id, user_input, tools_used_json, solved, recorded_at)
                    VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP)
                    """, sessionId, runId, userInput.substring(0, Math.min(500, userInput.length())),
                    Jsons.toJson(toolsUsed), solved);

            // 更新长期记忆
            memory.learn(sessionId, userInput, "QUERY", extractTargets(userInput),
                    toolsUsed, solved, "");

            log.debug("诊断记录: runId={} solved={} tools={}", runId, solved, toolsUsed);
        } catch (Exception e) {
            log.warn("记录诊断结果失败: {}", e.getMessage());
        }
    }

    /** 分布式轮询 — 多实例下只有抢占到任务的那个执行优化 */
    private void distributedPoll() {
        if (!enabled)
            return;
        var claimed = taskQueue.claim("optimizer");
        if (claimed.isEmpty())
            return;

        try {
            long taskId = ((Number) claimed.get().get("id")).longValue();
            log.info("实例 {} 执行优化", taskQueue.instanceId());
            OptimizationResult result = optimize();
            taskQueue.complete(taskId, Jsons.toJson(result.suggestions));
        } catch (Exception e) {
            log.error("优化执行失败: {}", e.getMessage());
        }
    }

    /** 定期优化 - 每天执行一次（保留兼容） */
    @Scheduled(cron = "0 0 3 * * ?") // 每天凌晨3点
    public void scheduledOptimization() {
        if (!enabled)
            return;
        try {
            optimize();
        } catch (Exception e) {
            log.warn("定期优化失败: {}", e.getMessage());
        }
    }

    /**
     * 执行优化分析
     */
    public OptimizationResult optimize() {
        int cycle = optimizationCycle.incrementAndGet();
        long start = System.currentTimeMillis();

        log.info("开始第 {} 轮自我优化...", cycle);

        OptimizationResult result = new OptimizationResult();
        result.cycle = cycle;
        result.startTime = start;

        try {
            // 1. 分析工具效果
            result.toolAnalysis = analyzeToolEffectiveness();

            // 2. 分析策略效果
            result.strategyAnalysis = analyzeStrategyEffectiveness();

            // 3. 调整异常检测阈值
            result.thresholdAdjustments = adjustAnomalyThresholds();

            // 4. 识别失败模式
            result.failedPatterns = identifyFailedPatterns();

            // 5. 生成优化建议
            result.suggestions = generateOptimizationSuggestions(result);

            // 6. 【闭环反馈】将优化结果应用到系统
            applyOptimizations(result);

            result.success = true;
            lastOptimizationTime = System.currentTimeMillis();

            log.info("第 {} 轮优化完成，耗时 {}ms，生成 {} 条建议",
                    cycle, result.duration(), result.suggestions.size());

        } catch (Exception e) {
            log.error("优化失败: {}", e.getMessage(), e);
            result.success = false;
            result.error = e.getMessage();
        }

        return result;
    }

    /**
     * 分析工具效果
     */
    private Map<String, ToolAnalysis> analyzeToolEffectiveness() {
        Map<String, ToolAnalysis> analysis = new HashMap<>();

        for (Map.Entry<String, ToolEffectiveness> entry : toolStats.entrySet()) {
            String tool = entry.getKey();
            ToolEffectiveness stats = entry.getValue();

            double successRate = (double) stats.successCount / stats.totalCount;
            double score = successRate * 0.7 + Math.max(0, 1 - stats.avgDuration / 10000) * 0.3;

            analysis.put(tool, new ToolAnalysis(
                    tool,
                    successRate,
                    stats.avgDuration,
                    score,
                    score > 0.8 ? "HIGH" : score > 0.5 ? "MEDIUM" : "LOW"));
        }

        return analysis;
    }

    /**
     * 分析策略效果
     */
    private List<StrategyAnalysis> analyzeStrategyEffectiveness() {
        List<StrategyAnalysis> results = new ArrayList<>();

        try {
            // 从决策日志分析不同策略的效果
            List<Map<String, Object>> recentDecisions = db.list("""
                    SELECT tools_used_json, solved, COUNT(*) as count
                    FROM decision_logs
                    WHERE recorded_at > DATE_SUB(NOW(), INTERVAL 7 DAY)
                    GROUP BY tools_used_json, solved
                    ORDER BY count DESC
                    LIMIT 20
                    """);

            for (Map<String, Object> row : recentDecisions) {
                String toolsJson = row.get("tools_used_json") != null
                    ? String.valueOf(row.get("tools_used_json")) : "[]";
                int count = ((Number) row.get("count")).intValue();
                boolean solved = Boolean.TRUE.equals(row.get("solved"));

                double solvedRate = solved ? (double) count / recentDecisions.size() : 0;

                results.add(new StrategyAnalysis(
                        toolsJson,
                        count,
                        solvedRate,
                        solved ? "有效" : "无效"));
            }
        } catch (Exception e) {
            log.warn("策略分析失败: {}", e.getMessage());
        }

        return results;
    }

    /**
     * 调整异常检测阈值
     */
    private List<ThresholdAdjustment> adjustAnomalyThresholds() {
        List<ThresholdAdjustment> adjustments = new ArrayList<>();

        try {
            // 优先使用预计算表，回退到原始表
            List<Map<String, Object>> metrics = db.list("""
                    SELECT
                        AVG(CASE WHEN metric_type = 'disk' THEN avg_value END) as avg_disk,
                        AVG(CASE WHEN metric_type = 'disk' THEN std_value END) as std_disk,
                        MAX(CASE WHEN metric_type = 'disk' THEN max_value END) as max_disk,
                        AVG(CASE WHEN metric_type = 'memory' THEN avg_value END) as avg_mem,
                        AVG(CASE WHEN metric_type = 'memory' THEN std_value END) as std_mem,
                        MAX(CASE WHEN metric_type = 'memory' THEN max_value END) as max_mem
                    FROM metrics_summary
                    WHERE metric_type IN ('disk', 'memory')
                      AND period_start > DATE_SUB(NOW(), INTERVAL 7 DAY)
                    """);

            // 如果预计算表没有数据，回退到原始表
            if (metrics.isEmpty() || metrics.get(0).get("avg_disk") == null) {
                metrics = db
                        .list("""
                                SELECT
                                    AVG(CASE WHEN metric_type = 'disk' THEN CAST(JSON_EXTRACT(metric_data, '$.usage') AS DOUBLE) END) as avg_disk,
                                    STDDEV(CASE WHEN metric_type = 'disk' THEN CAST(JSON_EXTRACT(metric_data, '$.usage') AS DOUBLE) END) as std_disk,
                                    MAX(CASE WHEN metric_type = 'disk' THEN CAST(JSON_EXTRACT(metric_data, '$.usage') AS DOUBLE) END) as max_disk,
                                    AVG(CASE WHEN metric_type = 'memory' THEN CAST(JSON_EXTRACT(metric_data, '$.usage') AS DOUBLE) END) as avg_mem,
                                    STDDEV(CASE WHEN metric_type = 'memory' THEN CAST(JSON_EXTRACT(metric_data, '$.usage') AS DOUBLE) END) as std_mem,
                                    MAX(CASE WHEN metric_type = 'memory' THEN CAST(JSON_EXTRACT(metric_data, '$.usage') AS DOUBLE) END) as max_mem
                                FROM metrics_history
                                WHERE metric_type IN ('disk', 'memory')
                                  AND collected_at > DATE_SUB(NOW(), INTERVAL 7 DAY)
                                """);
            }

            if (!metrics.isEmpty()) {
                Map<String, Object> stats = metrics.get(0);

                // 磁盘阈值调整
                double avgDisk = ((Number) stats.getOrDefault("avg_disk", 70.0)).doubleValue();
                double stdDisk = ((Number) stats.getOrDefault("std_disk", 5.0)).doubleValue();
                double maxDisk = ((Number) stats.getOrDefault("max_disk", 95.0)).doubleValue();

                // 建议阈值 = 均值 + 2倍标准差，上限不超过历史最大值
                double suggestedWarning = Math.min(avgDisk + 2 * stdDisk, maxDisk - 5);
                double suggestedCritical = Math.min(suggestedWarning + 10, maxDisk);

                adjustments.add(new ThresholdAdjustment(
                        "diskUsagePct",
                        suggestedWarning,
                        suggestedCritical,
                        "基于7天历史数据分析"));

                // 内存阈值调整
                double avgMem = ((Number) stats.getOrDefault("avg_mem", 75.0)).doubleValue();
                double stdMem = ((Number) stats.getOrDefault("std_mem", 5.0)).doubleValue();
                double maxMem = ((Number) stats.getOrDefault("max_mem", 95.0)).doubleValue();

                double memWarning = Math.min(avgMem + 2 * stdMem, maxMem - 5);
                double memCritical = Math.min(memWarning + 10, maxMem);

                adjustments.add(new ThresholdAdjustment(
                        "memUsagePct",
                        memWarning,
                        memCritical,
                        "基于7天历史数据分析"));
            }
        } catch (Exception e) {
            log.warn("阈值调整失败: {}", e.getMessage());
        }

        return adjustments;
    }

    /**
     * 识别失败模式
     */
    private List<FailedPattern> identifyFailedPatterns() {
        List<FailedPattern> patterns = new ArrayList<>();

        try {
            // 找出最近失败率高的诊断
            List<Map<String, Object>> failed = db.list("""
                    SELECT user_input, COUNT(*) as count, SUM(CASE WHEN solved THEN 1 ELSE 0 END) as solved
                    FROM decision_logs
                    WHERE recorded_at > DATE_SUB(NOW(), INTERVAL 7 DAY)
                    GROUP BY user_input
                    HAVING solved = 0
                    ORDER BY count DESC
                    LIMIT 10
                    """);

            for (Map<String, Object> row : failed) {
                patterns.add(new FailedPattern(
                        String.valueOf(row.get("user_input")),
                        ((Number) row.get("count")).intValue(),
                        "需要人工介入或扩展知识库"));
            }
        } catch (Exception e) {
            log.warn("失败模式识别失败: {}", e.getMessage());
        }

        return patterns;
    }

    /**
     * 生成优化建议
     */
    private List<String> generateOptimizationSuggestions(OptimizationResult result) {
        List<String> suggestions = new ArrayList<>();

        // 基于工具分析
        for (ToolAnalysis ta : result.toolAnalysis.values()) {
            if (ta.effectiveness().equals("LOW")) {
                suggestions.add("工具 [" + ta.toolName() + "] 成功率过低("
                        + String.format("%.1f", ta.successRate() * 100) + "%)，建议检查或替换");
            }
        }

        // 基于阈值调整
        for (ThresholdAdjustment adj : result.thresholdAdjustments) {
            suggestions.add("指标 [" + adj.metric() + "] 阈值已调整为: 警告="
                    + String.format("%.1f", adj.warning()) + "%, 严重="
                    + String.format("%.1f", adj.critical()) + "%");
        }

        // 基于失败模式
        for (FailedPattern fp : result.failedPatterns) {
            suggestions.add("高频失败问题: " + fp.pattern() + " (失败"
                    + fp.count() + "次)，建议补充相关知识库");
        }

        // 如果没有明显问题
        if (suggestions.isEmpty()) {
            suggestions.add("系统运行良好，未发现明显优化空间");
        }

        return suggestions;
    }

    /** 【闭环反馈】将优化结果应用到系统 */
    private void applyOptimizations(OptimizationResult result) {
        int appliedCount = 0;

        // 1. 应用阈值调整到 AnomalyDetector
        for (ThresholdAdjustment adj : result.thresholdAdjustments) {
            try {
                anomalyDetector.setThreshold(adj.metric(), adj.warning(), adj.critical());
                appliedCount++;
            } catch (Exception e) {
                log.warn("应用阈值失败 metric={}: {}", adj.metric(), e.getMessage());
            }
        }

        // 2. 将失败模式存入向量记忆，供后续语义检索
        for (FailedPattern fp : result.failedPatterns) {
            try {
                Map<String, Object> meta = new HashMap<>();
                meta.put("type", "failure_pattern");
                meta.put("failCount", fp.count());
                memory.learn(0L, fp.pattern(), "QUERY", List.of("system"), List.of(), false, fp.suggestion());
            } catch (Exception e) {
                log.warn("记录失败模式失败: {}", e.getMessage());
            }
        }

        // 3. 持久化优化日志
        try {
            db.insert(
                    "INSERT INTO optimization_logs (cycle, suggestions, threshold_changes, applied_at) VALUES (?,?,?,CURRENT_TIMESTAMP)",
                    result.cycle,
                    Jsons.toJson(result.suggestions),
                    Jsons.toJson(result.thresholdAdjustments));
        } catch (Exception e) {
            log.warn("持久化优化日志失败: {}", e.getMessage());
        }

        log.info("闭环应用完成: 共{}项优化", appliedCount);
    }

    /**
     * 持久化执行记录
     */
    private void persistExecutionRecord(Long runId, String toolName, boolean success,
            long duration, int outputLength) {
        try {
            db.insert("""
                    INSERT INTO execution_records (run_id, tool_name, success, duration_ms, output_length, recorded_at)
                    VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP)
                    """, runId, toolName, success, duration, outputLength);
        } catch (Exception e) {
            log.warn("持久化执行记录失败: {}", e.getMessage());
        }
    }

    /**
     * 从用户输入提取目标对象
     */
    private List<String> extractTargets(String userInput) {
        List<String> targets = new ArrayList<>();
        String lower = userInput.toLowerCase();

        if (lower.contains("磁盘") || lower.contains("硬盘") || lower.contains("空间"))
            targets.add("disk");
        if (lower.contains("进程") || lower.contains("cpu"))
            targets.add("process");
        if (lower.contains("网络") || lower.contains("端口") || lower.contains("连接"))
            targets.add("network");
        if (lower.contains("服务"))
            targets.add("service");
        if (lower.contains("日志"))
            targets.add("log");
        if (lower.contains("内存"))
            targets.add("memory");

        return targets.isEmpty() ? List.of("system") : targets;
    }

    /**
     * 加载工具统计数据
     */
    private void loadToolStats() {
        try {
            List<Map<String, Object>> rows = db.list("""
                    SELECT tool_name,
                           SUM(CASE WHEN success THEN 1 ELSE 0 END) as success_count,
                           COUNT(*) as total_count,
                           AVG(duration_ms) as avg_duration,
                           AVG(output_length) as avg_output
                    FROM execution_records
                    WHERE recorded_at > DATE_SUB(NOW(), INTERVAL 30 DAY)
                    GROUP BY tool_name
                    """);

            for (Map<String, Object> row : rows) {
                String toolName = String.valueOf(row.get("tool_name"));
                toolStats.put(toolName, new ToolEffectiveness(
                        toolName,
                        ((Number) row.get("success_count")).intValue(),
                        ((Number) row.get("total_count")).intValue(),
                        ((Number) row.getOrDefault("avg_duration", 0)).doubleValue(),
                        ((Number) row.getOrDefault("avg_output", 0)).doubleValue()));
            }
        } catch (Exception e) {
            log.warn("加载工具统计失败: {}", e.getMessage());
        }
    }

    // ==================== 对外接口 ====================

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Map<String, ToolEffectiveness> getToolStats() {
        return new HashMap<>(toolStats);
    }

    public long getLastOptimizationTime() {
        return lastOptimizationTime;
    }

    public OptimizationResult triggerOptimization() {
        return optimize();
    }

    // ==================== 数据模型 ====================

    public record ToolEffectiveness(
            String toolName,
            int successCount,
            int totalCount,
            double avgDuration,
            double avgOutputLength) {
    }

    public record ToolAnalysis(
            String toolName,
            double successRate,
            double avgDuration,
            double score,
            String effectiveness) {
    }

    public record StrategyAnalysis(
            String strategy,
            int usageCount,
            double solvedRate,
            String evaluation) {
    }

    public record ThresholdAdjustment(
            String metric,
            double warning,
            double critical,
            String reason) {
    }

    public record FailedPattern(
            String pattern,
            int count,
            String suggestion) {
    }

    public static class OptimizationResult {
        public int cycle;
        public boolean success;
        public String error;
        public long startTime;
        public Map<String, ToolAnalysis> toolAnalysis = new HashMap<>();
        public List<StrategyAnalysis> strategyAnalysis = new ArrayList<>();
        public List<ThresholdAdjustment> thresholdAdjustments = new ArrayList<>();
        public List<FailedPattern> failedPatterns = new ArrayList<>();
        public List<String> suggestions = new ArrayList<>();

        public long duration() {
            return System.currentTimeMillis() - startTime;
        }
    }
}
