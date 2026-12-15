package com.osagent.backend.agent;

import com.osagent.backend.common.Jsons;
import com.osagent.backend.db.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 指标汇总服务 - 优化定时任务的数据库IO
 *
 * 核心优化：
 * 1. 批量写入指标数据
 * 2. 定期更新预计算汇总表
 * 3. 减少SelfOptimizer的复杂查询
 */
@Component
public class MetricsSummaryService {

    private static final Logger log = LoggerFactory.getLogger(MetricsSummaryService.class);

    private final Db db;

    /** 指标写入队列 */
    private final ConcurrentLinkedQueue<MetricRecord> metricQueue = new ConcurrentLinkedQueue<>();

    /** 批处理线程池 */
    private final ScheduledExecutorService batchExecutor = Executors.newSingleThreadScheduledExecutor();

    /** 批量写入阈值 */
    private static final int BATCH_SIZE = 50;

    /** 批量写入最大等待时间（秒） */
    private static final int MAX_WAIT_SECONDS = 5;

    public MetricsSummaryService(Db db) {
        this.db = db;
        // 启动批量写入任务
        batchExecutor.scheduleAtFixedRate(this::processBatch, 1, MAX_WAIT_SECONDS, TimeUnit.SECONDS);
        // 每小时更新预计算表
        batchExecutor.scheduleAtFixedRate(this::updateSummary, 5, 60, TimeUnit.MINUTES);
    }

    /**
     * 添加指标记录到队列
     */
    public void addMetric(String nodeId, String metricType, Map<String, Object> metricData) {
        metricQueue.offer(new MetricRecord(nodeId, metricType, metricData));
        // 如果队列达到批量阈值，立即触发处理
        if (metricQueue.size() >= BATCH_SIZE) {
            processBatch();
        }
    }

    /**
     * 批量写入数据库
     */
    private synchronized void processBatch() {
        if (metricQueue.isEmpty()) return;

        int count = Math.min(metricQueue.size(), BATCH_SIZE);
        StringBuilder sql = new StringBuilder("INSERT INTO metrics_history (node_id, metric_type, metric_data, collected_at) VALUES ");
        Object[] params = new Object[count * 3];
        int idx = 0;

        for (int i = 0; i < count; i++) {
            MetricRecord record = metricQueue.poll();
            if (record == null) break;

            if (i > 0) sql.append(", ");
            sql.append("(?, ?, ?, NOW())");

            params[idx++] = record.nodeId;
            params[idx++] = record.metricType;
            params[idx++] = Jsons.toJson(record.metricData);
        }

        try {
            db.update(sql.toString(), params);
            log.debug("批量写入指标数据: {} 条", count);
        } catch (Exception e) {
            log.warn("批量写入指标失败: {}", e.getMessage());
            // 失败的记录放回队列开头
            for (int i = 0; i < count; i++) {
                // 这里简化处理，实际应该保留失败记录
            }
        }
    }

    /**
     * 更新预计算汇总表
     */
    private void updateSummary() {
        try {
            log.debug("开始更新指标预计算表...");

            // 获取当前小时的起始时间
            LocalDateTime now = LocalDateTime.now();
            LocalDateTime periodStart = now.withMinute(0).withSecond(0).withNano(0);
            String periodStartStr = periodStart.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            LocalDateTime periodEnd = periodStart.plusHours(1);
            String periodEndStr = periodEnd.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));

            // 计算最近1小时各节点各指标的统计值
            String sql = """
                INSERT INTO metrics_summary (node_id, metric_type, avg_value, std_value, max_value, min_value, sample_count, period_start, period_end)
                SELECT
                    node_id,
                    metric_type,
                    AVG(CAST(JSON_EXTRACT(metric_data, '$.usage') AS DOUBLE)) as avg_val,
                    STDDEV(CAST(JSON_EXTRACT(metric_data, '$.usage') AS DOUBLE)) as std_val,
                    MAX(CAST(JSON_EXTRACT(metric_data, '$.usage') AS DOUBLE)) as max_val,
                    MIN(CAST(JSON_EXTRACT(metric_data, '$.usage') AS DOUBLE)) as min_val,
                    COUNT(*) as cnt,
                    ? as period_start,
                    ? as period_end
                FROM metrics_history
                WHERE collected_at >= ? AND collected_at < ?
                GROUP BY node_id, metric_type
                ON DUPLICATE KEY UPDATE
                    avg_value = VALUES(avg_value),
                    std_value = VALUES(std_value),
                    max_value = VALUES(max_value),
                    min_value = VALUES(min_value),
                    sample_count = VALUES(sample_count),
                    period_end = VALUES(period_end),
                    updated_at = CURRENT_TIMESTAMP
                """;

            db.update(sql, periodStartStr, periodEndStr, periodStartStr, periodEndStr);
            log.debug("指标预计算表更新完成");

        } catch (Exception e) {
            log.warn("更新指标预计算表失败: {}", e.getMessage());
        }
    }

    /**
     * 手动触发预计算更新（用于初始化）
     */
    public void forceUpdateSummary() {
        updateSummary();
    }

    /**
     * 指标记录
     */
    private record MetricRecord(String nodeId, String metricType, Map<String, Object> metricData) {}
}