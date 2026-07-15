package com.osagent.backend.agent;

import com.osagent.backend.db.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import jakarta.annotation.PostConstruct;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 主动监控调度器 - 智能体的"定时闹钟"
 *
 * 负责：
 * 1. 定时触发主动感知
 * 2. 检测异常时自动触发诊断
 * 3. 异常通知推送
 * 4. 健康状态巡检
 */
@Component
public class ScheduledMonitor {

    private static final Logger log = LoggerFactory.getLogger(ScheduledMonitor.class);

    private final PerceptionService perception;
    private final DecisionEngine decisionEngine;
    private final Db db;

    /** 主动模式开关 */
    private volatile boolean proactiveMode = false;

    /** 巡检间隔（毫秒） */
    private volatile long inspectionIntervalMs = 60000; // 默认1分钟

    /** 上次巡检时间 */
    private volatile long lastInspectionTime = 0;

    /** 活跃告警追踪 */
    private final Set<String> activeAlerts = new HashSet<>();

    public ScheduledMonitor(PerceptionService perception, DecisionEngine decisionEngine, Db db) {
        this.perception = perception;
        this.decisionEngine = decisionEngine;
        this.db = db;
    }

    @PostConstruct
    public void init() {
        try {
            var opt = db.opt("SELECT setting_value FROM system_settings WHERE setting_key = 'agent.proactive_mode'");
            if (opt.isPresent()) {
                proactiveMode = Boolean.parseBoolean(String.valueOf(opt.get().get("setting_value")));
            }
        } catch (Exception e) {
            log.warn("读取主动模式配置失败，使用默认值: {}", e.getMessage());
        }
        log.info("ScheduledMonitor 初始化，主动模式: {}", proactiveMode);
    }

    // ==================== 主动感知调度 ====================

    /**
     * 定时感知调度 - 每分钟触发
     */
    @Scheduled(fixedRate = 60000)
    public void scheduledPerception() {
        if (!proactiveMode) return;

        try {
            long start = System.currentTimeMillis();
            log.debug("开始定时感知...");

            // 1. 采集所有节点指标
            perception.scheduledCollection();

            // 2. 检查健康状态
            Map<String, PerceptionService.HealthStatus> health = perception.getAllHealth();

            for (Map.Entry<String, PerceptionService.HealthStatus> entry : health.entrySet()) {
                String nodeId = entry.getKey();
                PerceptionService.HealthStatus status = entry.getValue();

                if (!status.status().equals("HEALTHY") && !status.status().equals("UNKNOWN")) {
                    handleUnhealthyNode(nodeId, status);
                }
            }

            lastInspectionTime = System.currentTimeMillis();
            log.debug("定时感知完成，耗时 {}ms", lastInspectionTime - start);

        } catch (Exception e) {
            log.warn("定时感知失败: {}", e.getMessage());
        }
    }

    /**
     * 处理不健康节点
     */
    private void handleUnhealthyNode(String nodeId, PerceptionService.HealthStatus status) {
        String alertKey = nodeId + ":" + status.status();

        if (activeAlerts.contains(alertKey)) {
            return;
        }

        log.warn("检测到节点 {} 健康异常: {} - {}", nodeId, status.status(), status.reason());
        activeAlerts.add(alertKey);

        try {
            createAlert(nodeId, status);

            if (status.status().equals("CRITICAL")) {
                triggerAutoDiagnosis(nodeId, status);
            }

        } finally {
            activeAlerts.remove(alertKey);
        }
    }

    /**
     * 创建告警通知
     */
    private void createAlert(String nodeId, PerceptionService.HealthStatus status) {
        try {
            String title = "节点 " + nodeId + " 健康异常";
            String content = status.status() + ": " + status.reason();
            long nid = Long.parseLong(nodeId);

            db.insert("""
                INSERT INTO notifications (user_id, type, title, content, severity, related_type, related_id)
                VALUES (0, 'SYSTEM_ALERT', ?, ?, ?, 'node', ?)
                """,
                title, content,
                status.status().equals("CRITICAL") ? "HIGH" : "MEDIUM",
                nid
            );

            log.info("已创建告警: {}", title);

        } catch (Exception e) {
            log.warn("创建告警失败: {}", e.getMessage());
        }
    }

    /**
     * 触发自动诊断（仅严重告警）
     */
    private void triggerAutoDiagnosis(String nodeId, PerceptionService.HealthStatus status) {
        try {
            long nid = Long.parseLong(nodeId);
            log.info("触发自动诊断: nodeId={} reason={}", nid, status.reason());

            // 获取节点信息
            var node = db.opt("SELECT node_name FROM nodes WHERE id = ?", nid);

            // 创建诊断会话
            String sessionTitle = "自动诊断-" + node.map(m -> m.get("node_name")).orElse("节点" + nid);

            long sessionId = db.insert("""
                INSERT INTO agent_sessions (user_id, node_id, title, model_name, status)
                VALUES (0, ?, ?, 'qwen-plus', 'OPEN')
                """, nid, sessionTitle);

            // 创建诊断运行
            long runId = db.insert("""
                INSERT INTO agent_runs (session_id, user_id, node_id, raw_input, status, trace_id)
                VALUES (?, 0, ?, ?, 'CREATED', ?)
                """,
                sessionId, nid,
                "自动诊断：" + status.reason(),
                java.util.UUID.randomUUID().toString()
            );

            // 记录为自动诊断
            db.update("""
                UPDATE agent_runs SET auto_diagnosis = TRUE WHERE id = ?
                """, runId);

            log.info("自动诊断任务已创建: runId={}", runId);

        } catch (Exception e) {
            log.warn("创建自动诊断失败: {}", e.getMessage());
        }
    }

    // ==================== 巡检报告 ====================

    /**
     * 生成巡检报告
     */
    public InspectionReport generateInspectionReport() {
        long start = System.currentTimeMillis();

        Map<String, PerceptionService.HealthStatus> health = perception.getAllHealth();

        int healthy = 0, warning = 0, degraded = 0, critical = 0, unknown = 0;

        for (PerceptionService.HealthStatus h : health.values()) {
            switch (h.status()) {
                case "HEALTHY" -> healthy++;
                case "WARNING" -> warning++;
                case "DEGRADED" -> degraded++;
                case "CRITICAL" -> critical++;
                default -> unknown++;
            }
        }

        List<Map<String, Object>> recentAlerts = new ArrayList<>();
        try {
            recentAlerts = db.list("""
                SELECT * FROM notifications
                WHERE type IN ('ANOMALY_ALERT', 'SYSTEM_ALERT')
                AND created_at > DATE_SUB(NOW(), INTERVAL 1 HOUR)
                ORDER BY created_at DESC
                LIMIT 10
                """);
        } catch (Exception ignored) {}

        return new InspectionReport(
            System.currentTimeMillis() - start,
            health.size(),
            healthy, warning, degraded, critical, unknown,
            recentAlerts
        );
    }

    // ==================== 配置接口 ====================

    public void setProactiveMode(boolean enabled) {
        this.proactiveMode = enabled;
        try {
            int updated = db.jdbc().update(
                "UPDATE system_settings SET setting_value = ?, updated_at = CURRENT_TIMESTAMP WHERE setting_key = ?",
                String.valueOf(enabled), "agent.proactive_mode"
            );
            if (updated == 0) {
                db.jdbc().update(
                    "INSERT INTO system_settings (setting_key, setting_value) VALUES (?, ?)",
                    "agent.proactive_mode", String.valueOf(enabled)
                );
            }
        } catch (Exception e) {
            log.warn("保存主动模式配置失败: {}", e.getMessage());
        }
        log.info("主动监控模式: {}", enabled ? "启用" : "禁用");
    }

    public boolean isProactiveMode() {
        return proactiveMode;
    }

    public void setInspectionInterval(long intervalMs) {
        this.inspectionIntervalMs = intervalMs;
        log.info("巡检间隔调整为: {}ms", intervalMs);
    }

    public long getLastInspectionTime() {
        return lastInspectionTime;
    }

    // ==================== 数据模型 ====================

    public record InspectionReport(
        long generationTimeMs,
        int totalNodes,
        int healthy,
        int warning,
        int degraded,
        int critical,
        int unknown,
        List<Map<String, Object>> recentAlerts
    ) {}
}
