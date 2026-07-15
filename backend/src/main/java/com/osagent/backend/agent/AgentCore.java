package com.osagent.backend.agent;

import com.osagent.backend.db.Db;
import com.osagent.backend.common.Jsons;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 智能体核心 - AgentCore
 *
 * 这是 OS-Agent 的真正"智能体"核心，整合了：
 * 1. 主动感知层 (PerceptionService)
 * 2. 长期记忆 (LongTermMemory)
 * 3. 自主决策引擎 (DecisionEngine)
 * 4. 自我优化器 (SelfOptimizer)
 * 5. 主动监控调度器 (ScheduledMonitor)
 *
 * 与原有 AgentService 的区别：
 * - AgentService: 被动响应用户问答的工作流引擎
 * - AgentCore: 主动感知、自主决策、持续学习的真正智能体
 */
@Service
public class AgentCore {

    private static final Logger log = LoggerFactory.getLogger(AgentCore.class);

    private final Db db;
    private final PerceptionService perception;
    private final LongTermMemory memory;
    private final DecisionEngine decisionEngine;
    private final SelfOptimizer optimizer;
    private final ScheduledMonitor monitor;

    /** 智能体实例状态 */
    private final Map<Long, AgentInstance> instances = new ConcurrentHashMap<>();

    public AgentCore(Db db, PerceptionService perception, LongTermMemory memory,
                    DecisionEngine decisionEngine, SelfOptimizer optimizer,
                    ScheduledMonitor monitor) {
        this.db = db;
        this.perception = perception;
        this.memory = memory;
        this.decisionEngine = decisionEngine;
        this.optimizer = optimizer;
        this.monitor = monitor;
    }

    // ==================== 智能体生命周期 ====================

    /**
     * 创建智能体实例
     */
    public Long createInstance(Long userId, Long nodeId, String name) {
        long now = System.currentTimeMillis();
        String instanceName = name != null ? name : "Agent-" + now;
        AgentInstance instance = new AgentInstance(
            now, now, userId, nodeId, instanceName);
        instances.put(instance.id(), instance);
        log.info("创建智能体实例: id={} name={} userId={} nodeId={}",
            instance.id(), instance.name(), userId, nodeId);
        return instance.id();
    }

    /**
     * 获取智能体实例
     */
    public Optional<AgentInstance> getInstance(Long instanceId) {
        return Optional.ofNullable(instances.get(instanceId));
    }

    /**
     * 获取用户的所有实例
     */
    public List<AgentInstance> getUserInstances(Long userId) {
        return instances.values().stream()
            .filter(i -> i.userId().equals(userId))
            .toList();
    }

    /**
     * 激活主动感知模式
     */
    public void enableActivePerception(Long instanceId) {
        instances.computeIfPresent(instanceId, (k, v) -> {
            v.proactive(true);
            return v;
        });
        perception.setEnabled(true);
        monitor.setProactiveMode(true);
        log.info("实例 {} 激活主动感知", instanceId);
    }

    /**
     * 禁用主动感知模式
     */
    public void disableActivePerception(Long instanceId) {
        instances.computeIfPresent(instanceId, (k, v) -> {
            v.proactive(false);
            return v;
        });
        monitor.setProactiveMode(false);
        log.info("实例 {} 停用主动感知", instanceId);
    }

    // ==================== 自主决策 ====================

    /**
     * 自主决策入口 - 由 AgentService 在处理消息时调用
     *
     * 返回决策结果，AgentService 根据决策结果决定如何执行
     */
    public DecisionEngine.Decision makeDecision(Long instanceId, String userInput,
                                               Map<String, Object> intent,
                                               DecisionEngine.ExecutionContext context) {
        AgentInstance instance = instances.get(instanceId);
        if (instance == null) {
            log.warn("未找到智能体实例: {}", instanceId);
            return DecisionEngine.Decision.unknown().build();
        }

        // 使用决策引擎做决策
        DecisionEngine.Decision decision = decisionEngine.decide(
            instance.id(), userInput, intent, context);

        log.info("实例 {} 决策: action={} reason={}",
            instanceId, decision.action(), decision.reason());

        return decision;
    }

    /**
     * 选择工具 - 结合历史效果和当前状态
     */
    public List<DecisionEngine.ToolChoice> selectTools(Long instanceId, String intentType,
                                                      List<String> targets) {
        DecisionEngine.ExecutionContext ctx = decisionEngine.getContext(instanceId);
        if (ctx == null) {
            ctx = decisionEngine.createContext(instanceId);
        }
        return decisionEngine.selectTools(intentType, targets, ctx);
    }

    /**
     * 评估执行结果
     */
    public DecisionEngine.ActionResult evaluateResult(Long instanceId,
                                                      DecisionEngine.ActionResult result) {
        DecisionEngine.ExecutionContext ctx = decisionEngine.getContext(instanceId);
        if (ctx == null) {
            ctx = decisionEngine.createContext(instanceId);
        }
        return decisionEngine.evaluate(result, ctx);
    }

    // ==================== 感知与学习 ====================

    /**
     * 触发感知
     */
    public void perceive(String nodeId) {
        if (nodeId != null) {
            perception.collectRemoteNode(nodeId);
        } else {
            perception.collectRemoteNodes();
        }
    }

    /**
     * 获取节点健康状态
     */
    public PerceptionService.HealthStatus getHealth(String nodeId) {
        return perception.getHealth(nodeId);
    }

    /**
     * 获取所有节点健康状态
     */
    public Map<String, PerceptionService.HealthStatus> getAllHealth() {
        return perception.getAllHealth();
    }

    /**
     * 记录诊断结果供学习
     */
    public void recordDiagnosis(Long sessionId, Long runId, String userInput,
                              List<String> toolsUsed, boolean solved) {
        optimizer.recordDiagnosis(sessionId, runId, userInput, toolsUsed, solved);
    }

    /**
     * 记录工具执行结果
     */
    public void recordToolExecution(Long runId, String toolName, boolean success,
                                   long duration, int outputLength) {
        optimizer.recordExecution(runId, toolName, success, duration, outputLength);
    }

    /**
     * 触发自我优化
     */
    public SelfOptimizer.OptimizationResult optimize() {
        return optimizer.triggerOptimization();
    }

    // ==================== 巡检与报告 ====================

    /**
     * 生成巡检报告
     */
    public ScheduledMonitor.InspectionReport generateInspectionReport() {
        return monitor.generateInspectionReport();
    }

    /**
     * 获取记忆统计
     */
    public Map<String, Object> getMemoryStats() {
        return memory.getStats();
    }

    /**
     * 获取工具效果统计
     */
    public Map<String, SelfOptimizer.ToolEffectiveness> getToolStats() {
        return optimizer.getToolStats();
    }

    /**
     * 获取优化结果
     */
    public SelfOptimizer.OptimizationResult getLastOptimization() {
        return optimizer.triggerOptimization();
    }

    // ==================== 智能体状态 ====================

    /**
     * 智能体实例状态
     */
    public static class AgentInstance {
        private final Long id;
        private final long createdAt;
        private final Long userId;
        private final Long nodeId;
        private final String name;
        private boolean proactive;
        private long lastActiveAt;
        private int totalDecisions;
        private int successfulDecisions;

        public AgentInstance(Long id, long createdAt, Long userId, Long nodeId, String name) {
            this.id = id;
            this.createdAt = createdAt;
            this.userId = userId;
            this.nodeId = nodeId;
            this.name = name;
            this.proactive = false;
            this.lastActiveAt = createdAt;
            this.totalDecisions = 0;
            this.successfulDecisions = 0;
        }

        public Long id() { return id; }
        public long createdAt() { return createdAt; }
        public Long userId() { return userId; }
        public Long nodeId() { return nodeId; }
        public String name() { return name; }
        public boolean proactive() { return proactive; }
        public void proactive(boolean v) { this.proactive = v; }
        public long lastActiveAt() { return lastActiveAt; }
        public void lastActiveAt(long v) { this.lastActiveAt = v; }
        public int totalDecisions() { return totalDecisions; }
        public void totalDecisions(int v) { this.totalDecisions = v; }
        public int successfulDecisions() { return successfulDecisions; }
        public void successfulDecisions(int v) { this.successfulDecisions = v; }
    }
}
