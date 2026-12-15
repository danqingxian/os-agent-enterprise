package com.osagent.backend.agent;

import com.osagent.backend.db.Db;
import com.osagent.backend.common.Jsons;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import jakarta.annotation.PostConstruct;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 自主决策引擎 - 智能体的"大脑皮层"
 *
 * 核心能力：
 * 1. 动态行动选择 - 不依赖固定管线，根据状态自主决定下一步
 * 2. 多目标推理 - 同时考虑多个目标并权衡
 * 3. 条件触发决策 - 基于环境状态决定是否行动
 * 4. 回退策略 - 方案失败时自动切换备选方案
 */
@Component
public class DecisionEngine {

    private static final Logger log = LoggerFactory.getLogger(DecisionEngine.class);

    private final Db db;
    private final LlmGateway llm;
    private final LongTermMemory memory;
    private final PerceptionService perception;

    /** 决策模式配置 */
    private volatile DecisionMode mode = DecisionMode.ASSISTED;

    /** 当前活跃目标栈 */
    private final Deque<Goal> activeGoals = new ArrayDeque<>();

    /** 执行上下文 */
    private final ConcurrentHashMap<Long, ExecutionContext> executionContexts = new ConcurrentHashMap<>();

    public DecisionEngine(Db db, LlmGateway llm, LongTermMemory memory, PerceptionService perception) {
        this.db = db;
        this.llm = llm;
        this.memory = memory;
        this.perception = perception;
    }

    @PostConstruct
    public void init() {
        log.info("DecisionEngine 初始化，决策模式: {}", mode);
    }

    // ==================== 核心决策能力 ====================

    /**
     * 动态决定下一步行动 - 替代固定管线的核心方法
     *
     * @param sessionId 会话ID
     * @param userInput 用户输入
     * @param intent 分析后的意图
     * @param context 执行上下文（历史、状态等）
     * @return 决策结果：下一步行动 + 理由
     */
    public Decision decide(Long sessionId, String userInput, Map<String, Object> intent,
                          ExecutionContext context) {
        String intentType = String.valueOf(intent.getOrDefault("intentType", "QUERY"));

        // 1. 检查是否需要主动感知
        if (shouldPerceive(userInput, intentType)) {
            return Decision.perceive("检测到需要环境感知，采集系统指标")
                .action(Action.PERCEIVE)
                .build();
        }

        // 2. 检索历史经验
        List<String> targets = extractTargets(intent);
        List<LongTermMemory.DiagnosticPattern> similar = memory.retrieveSimilar(
            userInput, intentType, targets);

        if (!similar.isEmpty()) {
            // 有成功经验，优先复用
            LongTermMemory.DiagnosticPattern best = similar.get(0);
            if (best.successRate() > 0.7) {
                log.info("决策: 复用历史成功模式 fingerprint={} successRate={}",
                    best.fingerprint(), best.successRate());

                List<String> recommendedTools = memory.recommendTools(intentType, targets);
                return Decision.reuse(best)
                    .action(Action.USE_TOOLS)
                    .tools(recommendedTools)
                    .reason("历史成功率 " + String.format("%.0f", best.successRate() * 100) + "%")
                    .pattern(best)
                    .build();
            }
        }

        // 3. 基于当前状态决策
        return decideBasedOnState(sessionId, userInput, intentType, targets, context);
    }

    /**
     * 决定使用哪些工具 - 替代 PlannerService 的静态规划
     */
    public List<ToolChoice> selectTools(String intentType, List<String> targetObjects,
                                        ExecutionContext context) {
        // 1. 获取长期记忆推荐的工具
        List<String> memoryRecommended = memory.recommendTools(intentType, targetObjects);

        // 2. 获取当前健康状态
        Map<String, PerceptionService.HealthStatus> health = perception.getAllHealth();

        // 3. 根据健康状态调整工具优先级
        List<ToolChoice> choices = new ArrayList<>();

        for (String tool : memoryRecommended) {
            double successRate = memory.getToolSuccessRate(tool);

            // 考虑健康状态调整
            double healthFactor = 1.0;
            for (PerceptionService.HealthStatus hs : health.values()) {
                if (hs.status().equals("CRITICAL")) {
                    // 关键指标异常时，优先选择诊断类工具
                    if (!tool.contains("status") && !tool.contains("query")) {
                        healthFactor *= 0.8;
                    }
                }
            }

            double adjustedRate = successRate * healthFactor;
            choices.add(new ToolChoice(tool, adjustedRate, ""));

            // 如果健康状态严重，添加更多诊断工具
            if (health.values().stream().anyMatch(h -> h.status().equals("CRITICAL"))) {
                if (!choices.contains(tool)) {
                    choices.add(new ToolChoice(tool, adjustedRate * 0.9, "健康状态警告"));
                }
            }
        }

        // 4. 按效果排序
        choices.sort((a, b) -> Double.compare(b.successRate(), a.successRate()));

        return choices;
    }

    /**
     * 评估行动结果，决定下一步
     */
    public ActionResult evaluate(ActionResult result, ExecutionContext context) {
        if (result.success()) {
            // 成功：检查是否达成目标
            if (context.isGoalAchieved(result.data())) {
                return ActionResult.success("目标已达成", result.data())
                    .nextAction(Action.STOP);
            } else {
                // 目标未完全达成，继续
                return ActionResult.success("部分成功，继续诊断", Map.of())
                    .nextAction(Action.CONTINUE);
            }
        } else {
            // 失败：尝试替代方案
            if (context.hasFallback()) {
                return ActionResult.failure("原方案失败，尝试替代方案")
                    .fallback(context.getFallback())
                    .nextAction(Action.FALLBACK);
            } else {
                return ActionResult.failure("无可用替代方案，需要人工介入")
                    .nextAction(Action.ESCALATE);
            }
        }
    }

    /**
     * 决策是否需要主动感知
     */
    private boolean shouldPerceive(String userInput, String intentType) {
        // 系统级查询关键字
        String lower = userInput.toLowerCase();
        if (lower.contains("系统") || lower.contains("整体") || lower.contains("概览")
            || lower.contains("健康") || lower.contains("状态")) {
            return true;
        }

        // 主动感知模式时，定时触发
        if (mode == DecisionMode.PROACTIVE) {
            // 检查是否有节点异常
            return perception.getAllHealth().values().stream()
                .anyMatch(h -> !h.status().equals("HEALTHY"));
        }

        return false;
    }

    /**
     * 基于当前状态做决策
     */
    private Decision decideBasedOnState(Long sessionId, String userInput,
                                       String intentType, List<String> targets,
                                       ExecutionContext context) {

        // 检查是否有活跃的异常告警
        List<AnomalyDetector.Anomaly> anomalies = checkForAnomalies();

        if (!anomalies.isEmpty()) {
            return Decision.anomalyDetected(anomalies)
                .action(Action.DIAGNOSE_ANOMALY)
                .reason("检测到 " + anomalies.size() + " 个异常，需要诊断")
                .build();
        }

        // LLM驱动的动态决策 — 替代硬编码 switch
        try {
            String systemPrompt = "你是智能决策助手。根据用户意图和上下文决定行动。输出JSON: {\"action\":\"USE_TOOLS|CHANGE_WITH_APPROVAL|CHAT|DIAGNOSE_ANOMALY\",\"reason\":\"决策理由\"}";
            String userPrompt = "意图类型: " + intentType
                + "\n用户输入: " + userInput
                + "\n历史工具: " + String.join(",", memory.recommendTools(intentType, targets))
                + "\n请输出JSON。";


                Map<String, Object> llmResult = llm.chatForJson(systemPrompt, userPrompt);
            String action = String.valueOf(llmResult.getOrDefault("action", "USE_TOOLS"));
            String reason = String.valueOf(llmResult.getOrDefault("reason", "基于意图分析"));

            switch (action) {
                case "CHANGE_WITH_APPROVAL" ->
                    { return Decision.change().action(Action.CHANGE_WITH_APPROVAL).reason(reason).build(); }
                case "CHAT" ->
                    { return Decision.chat().action(Action.CHAT).reason(reason).build(); }
                case "DIAGNOSE_ANOMALY" ->
                    { return Decision.anomalyDetected(anomalies).action(Action.DIAGNOSE_ANOMALY).reason(reason).build(); }
                default ->
                    { return Decision.query().action(Action.USE_TOOLS)
                        .tools(memory.recommendTools(intentType, targets)).reason(reason).build(); }
            }
        } catch (Exception e) {
            log.warn("LLM决策失败，使用兜底规则: {}", e.getMessage());
            // 兜底规则
            return Decision.query()
                .action(Action.USE_TOOLS)
                .tools(memory.recommendTools(intentType, targets))
                .reason("查询意图，使用诊断工具")
                .build();
        }
    }

    /**
     * 检查是否有活跃异常
     */
    private List<AnomalyDetector.Anomaly> checkForAnomalies() {
        List<AnomalyDetector.Anomaly> anomalies = new ArrayList<>();

        for (Map.Entry<String, PerceptionService.HealthStatus> entry :
             perception.getAllHealth().entrySet()) {
            if (!entry.getValue().status().equals("HEALTHY")) {
                anomalies.add(new AnomalyDetector.Anomaly(
                    AnomalyDetector.AnomalyType.COMBINED,
                    "节点 " + entry.getKey() + " 健康状态: " + entry.getValue().status(),
                    0.5,
                    0.5,
                    Map.of("nodeId", entry.getKey())
                ));
            }
        }

        return anomalies;
    }

    /**
     * 从意图中提取目标对象
     */
    @SuppressWarnings("unchecked")
    private List<String> extractTargets(Map<String, Object> intent) {
        Object targets = intent.get("targetObjects");
        if (targets instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    // ==================== 决策上下文管理 ====================

    public ExecutionContext createContext(Long sessionId) {
        ExecutionContext ctx = new ExecutionContext(sessionId);
        executionContexts.put(sessionId, ctx);
        return ctx;
    }

    public ExecutionContext getContext(Long sessionId) {
        return executionContexts.get(sessionId);
    }

    public void removeContext(Long sessionId) {
        executionContexts.remove(sessionId);
    }

    public void setMode(DecisionMode mode) {
        this.mode = mode;
        log.info("决策模式切换为: {}", mode);
    }

    public DecisionMode getMode() {
        return mode;
    }

    // ==================== 数据模型 ====================

    public enum DecisionMode {
        ASSISTED,     // 辅助模式：主要依赖用户触发
        PROACTIVE,    // 主动模式：自动感知和诊断
        AUTONOMOUS    // 自主模式：完全自主决策
    }

    public enum Action {
        PERCEIVE,         // 感知环境
        USE_TOOLS,        // 使用工具
        DIAGNOSE_ANOMALY, // 诊断异常
        CHANGE_WITH_APPROVAL, // 变更（需审批）
        CHAT,             // 闲聊
        CONTINUE,         // 继续当前目标
        FALLBACK,         // 使用备用方案
        ESCALATE,         // 升级/人工介入
        STOP              // 停止
    }

    public static class Decision {
        private Action action;
        private List<String> tools = List.of();
        private String reason = "";
        private LongTermMemory.DiagnosticPattern pattern;
        private List<AnomalyDetector.Anomaly> anomalies;

        public static Decision perceive(String reason) {
            Decision d = new Decision();
            d.reason = reason;
            return d;
        }

        public static Decision query() { return new Decision(); }
        public static Decision change() { return new Decision(); }
        public static Decision chat() { return new Decision(); }
        public static Decision unknown() { return new Decision(); }
        public static Decision anomalyDetected(List<AnomalyDetector.Anomaly> anomalies) {
            Decision d = new Decision();
            d.anomalies = anomalies;
            return d;
        }
        public static Decision reuse(LongTermMemory.DiagnosticPattern pattern) {
            Decision d = new Decision();
            d.pattern = pattern;
            return d;
        }

        public Decision action(Action action) { this.action = action; return this; }
        public Decision tools(List<String> tools) { this.tools = tools; return this; }
        public Decision reason(String reason) { this.reason = reason; return this; }
        public Decision pattern(LongTermMemory.DiagnosticPattern pattern) { this.pattern = pattern; return this; }
        public Decision build() { return this; }

        public Action action() { return action; }
        public List<String> tools() { return tools; }
        public String reason() { return reason; }
        public LongTermMemory.DiagnosticPattern pattern() { return pattern; }
        public List<AnomalyDetector.Anomaly> anomalies() { return anomalies; }
    }

    public record ToolChoice(String toolName, double successRate, String reason) {}

    public static class ExecutionContext {
        private final Long sessionId;
        private final List<String> usedTools = new ArrayList<>();
        private final List<ActionResult> history = new ArrayList<>();
        private Goal currentGoal;
        private List<String> fallbackTools;
        private Map<String, Object> metadata = new HashMap<>();

        public ExecutionContext(Long sessionId) {
            this.sessionId = sessionId;
        }

        public void addUsedTool(String tool) { usedTools.add(tool); }

        public void addResult(ActionResult result) { history.add(result); }

        public boolean isGoalAchieved(Map<String, Object> data) {
            // 简单判断：如果有工具成功执行且有有效输出，则认为部分达成
            return history.stream().anyMatch(r -> r.success())
                && data != null && !data.isEmpty();
        }

        public boolean hasFallback() {
            return fallbackTools != null && !fallbackTools.isEmpty();
        }

        public List<String> getFallback() { return fallbackTools; }
        public void setFallbackTools(List<String> tools) { this.fallbackTools = tools; }

        public Long sessionId() { return sessionId; }
        public List<String> usedTools() { return usedTools; }
        public List<ActionResult> history() { return history; }
        public Goal currentGoal() { return currentGoal; }
        public void setGoal(Goal goal) { this.currentGoal = goal; }
    }

    public static class ActionResult {
        private boolean success;
        private String message;
        private Map<String, Object> data;
        private Action nextAction;
        private List<String> fallback;

        public static ActionResult success(String message, Map<String, Object> data) {
            ActionResult r = new ActionResult();
            r.success = true;
            r.message = message;
            r.data = data;
            return r;
        }

        public static ActionResult failure(String message) {
            ActionResult r = new ActionResult();
            r.success = false;
            r.message = message;
            return r;
        }

        public ActionResult nextAction(Action nextAction) {
            this.nextAction = nextAction;
            return this;
        }

        public ActionResult fallback(List<String> fallback) {
            this.fallback = fallback;
            return this;
        }

        public boolean success() { return success; }
        public String message() { return message; }
        public Map<String, Object> data() { return data; }
        public Action nextAction() { return nextAction; }
        public List<String> fallback() { return fallback; }
    }

    public static class Goal {
        private String description;
        private double progress;
        private boolean achieved;
        private List<String> criteria;

        public Goal(String description) { this.description = description; }
        public void setProgress(double progress) { this.progress = progress; }
        public void setAchieved(boolean achieved) { this.achieved = achieved; }
    }
}
