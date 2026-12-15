package com.osagent.backend.agent;

import com.osagent.backend.db.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 数据清理服务 - 定时清理过期数据
 *
 * 作为 MySQL 事件调度器的冗余保障，同时清理其他无事件调度的表
 */
@Component
public class DataCleanupService {

    private static final Logger log = LoggerFactory.getLogger(DataCleanupService.class);

    private final Db db;
    private final MetricsHistoryRepository metricsHistory;

    /** 保留天数配置 */
    @Value("${app.data.retention.metrics-days:30}")
    private int metricsRetentionDays;

    @Value("${app.data.retention.messages-days:90}")
    private int messagesRetentionDays;

    @Value("${app.data.retention.logs-days:90}")
    private int logsRetentionDays;

    @Value("${app.data.retention.invocations-days:180}")
    private int invocationsRetentionDays;

    @Value("${app.data.retention.summary-days:90}")
    private int summaryRetentionDays;

    @Value("${app.data.retention.notifications-days:30}")
    private int notificationsRetentionDays;

    @Value("${app.data.retention.runs-days:365}")
    private int runsRetentionDays;

    /** 清理任务调度器 */
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
        r -> {
            Thread t = new Thread(r, "data-cleanup");
            t.setDaemon(true);
            return t;
        }
    );

    public DataCleanupService(Db db, MetricsHistoryRepository metricsHistory) {
        this.db = db;
        this.metricsHistory = metricsHistory;
    }

    @PostConstruct
    public void init() {
        // 启动后5分钟开始，每天执行一次
        scheduler.scheduleAtFixedRate(this::cleanupAll, 300, 86400, TimeUnit.SECONDS);
        log.info("数据清理服务已启动，metrics保留{}天，messages保留{}天",
            metricsRetentionDays, messagesRetentionDays);
    }

    @PreDestroy
    public void shutdown() {
        scheduler.shutdown();
    }

    /**
     * 执行所有数据清理任务
     */
    private void cleanupAll() {
        try {
            log.info("开始数据清理任务...");
            long start = System.currentTimeMillis();

            int totalDeleted = 0;

            // 1. 清理 metrics_history（主表）
            totalDeleted += cleanMetricsHistory();

            // 2. 清理 metrics_summary（预计算表）
            totalDeleted += cleanMetricsSummary();

            // 3. 清理 agent_messages（会话消息）
            totalDeleted += cleanAgentMessages();

            // 4. 清理 decision_logs（决策日志）
            totalDeleted += cleanDecisionLogs();

            // 5. 清理 tool_invocations（工具调用记录）
            totalDeleted += cleanToolInvocations();

            // 6. 清理 notifications（通知）
            totalDeleted += cleanNotifications();

            // 7. 清理 agent_runs（运行记录）
            totalDeleted += cleanAgentRuns();

            // 8. 清理 old 表（迁移遗留）
            totalDeleted += cleanOldTables();

            long duration = System.currentTimeMillis() - start;
            log.info("数据清理完成，共删除 {} 条记录，耗时 {}ms", totalDeleted, duration);

        } catch (Exception e) {
            log.error("数据清理任务失败: {}", e.getMessage(), e);
        }
    }

    /** 清理指标历史 */
    private int cleanMetricsHistory() {
        try {
            int deleted = metricsHistory.cleanOldMetrics(metricsRetentionDays);
            if (deleted > 0) {
                log.info("清理 metrics_history: 删除 {} 条过期记录（保留{}天）", deleted, metricsRetentionDays);
            }
            return deleted;
        } catch (Exception e) {
            log.warn("清理 metrics_history 失败: {}", e.getMessage());
            return 0;
        }
    }

    /** 清理指标预计算汇总 */
    private int cleanMetricsSummary() {
        try {
            int deleted = db.update(
                "DELETE FROM metrics_summary WHERE period_start < DATE_SUB(NOW(), INTERVAL " + summaryRetentionDays + " DAY)"
            );
            if (deleted > 0) {
                log.info("清理 metrics_summary: 删除 {} 条过期记录（保留{}天）", deleted, summaryRetentionDays);
            }
            return deleted;
        } catch (Exception e) {
            log.warn("清理 metrics_summary 失败: {}", e.getMessage());
            return 0;
        }
    }

    /** 清理会话消息 */
    private int cleanAgentMessages() {
        try {
            int deleted = db.update(
                "DELETE FROM agent_messages WHERE created_at < DATE_SUB(NOW(), INTERVAL " + messagesRetentionDays + " DAY)"
            );
            if (deleted > 0) {
                log.info("清理 agent_messages: 删除 {} 条过期记录（保留{}天）", deleted, messagesRetentionDays);
            }
            return deleted;
        } catch (Exception e) {
            log.warn("清理 agent_messages 失败: {}", e.getMessage());
            return 0;
        }
    }

    /** 清理决策日志 */
    private int cleanDecisionLogs() {
        try {
            int deleted = db.update(
                "DELETE FROM decision_logs WHERE recorded_at < DATE_SUB(NOW(), INTERVAL " + logsRetentionDays + " DAY)"
            );
            if (deleted > 0) {
                log.info("清理 decision_logs: 删除 {} 条过期记录（保留{}天）", deleted, logsRetentionDays);
            }
            return deleted;
        } catch (Exception e) {
            log.warn("清理 decision_logs 失败: {}", e.getMessage());
            return 0;
        }
    }

    /** 清理工具调用记录 */
    private int cleanToolInvocations() {
        try {
            int deleted = db.update(
                "DELETE FROM tool_invocations WHERE created_at < DATE_SUB(NOW(), INTERVAL " + invocationsRetentionDays + " DAY)"
            );
            if (deleted > 0) {
                log.info("清理 tool_invocations: 删除 {} 条过期记录（保留{}天）", deleted, invocationsRetentionDays);
            }
            return deleted;
        } catch (Exception e) {
            log.warn("清理 tool_invocations 失败: {}", e.getMessage());
            return 0;
        }
    }

    /** 清理通知 */
    private int cleanNotifications() {
        try {
            int deleted = db.update(
                "DELETE FROM notifications WHERE created_at < DATE_SUB(NOW(), INTERVAL " + notificationsRetentionDays + " DAY)"
            );
            if (deleted > 0) {
                log.info("清理 notifications: 删除 {} 条过期记录（保留{}天）", deleted, notificationsRetentionDays);
            }
            return deleted;
        } catch (Exception e) {
            log.warn("清理 notifications 失败: {}", e.getMessage());
            return 0;
        }
    }

    /** 清理运行记录 */
    private int cleanAgentRuns() {
        try {
            // agent_runs 无 created_at 列，创建时间列为 started_at
            int deleted = db.update(
                "DELETE FROM agent_runs WHERE started_at < DATE_SUB(NOW(), INTERVAL " + runsRetentionDays + " DAY)"
            );
            if (deleted > 0) {
                log.info("清理 agent_runs: 删除 {} 条过期记录（保留{}天）", deleted, runsRetentionDays);
            }
            return deleted;
        } catch (Exception e) {
            log.warn("清理 agent_runs 失败: {}", e.getMessage());
            return 0;
        }
    }

    /** 清理旧表（迁移遗留） */
    private int cleanOldTables() {
        int total = 0;
        try {
            // 清理 safety_decisions（如果存在）
            int deleted = db.update("DELETE FROM safety_decisions WHERE created_at < DATE_SUB(NOW(), INTERVAL " + logsRetentionDays + " DAY)");
            total += deleted;
            if (deleted > 0) {
                log.info("清理 safety_decisions: 删除 {} 条过期记录", deleted);
            }
        } catch (Exception ignored) {}
        return total;
    }

    /**
     * 手动触发清理（用于测试或紧急清理）
     */
    public int triggerCleanup() {
        log.info("手动触发数据清理...");
        cleanupAll();
        return 0; // 返回值可改为实际删除数
    }
}
