package com.osagent.backend.service;

import com.osagent.backend.db.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * 指标趋势服务
 * 全部基于真实采集的 node_metrics 数据，不再生成模拟曲线。
 */
@Service
public class MetricsService {

    private static final Logger log = LoggerFactory.getLogger(MetricsService.class);

    private final NodeMetricsService nodeMetrics;
    private final Db db;

    public MetricsService(NodeMetricsService nodeMetrics, Db db) {
        this.nodeMetrics = nodeMetrics;
        this.db = db;
    }

    /**
     * 获取指标趋势数据
     * @param range 时间范围：24h, 7d, 30d
     * @return 真实历史趋势（cpu/mem/disk + 时间标签），无数据时返回空数组
     */
    public Map<String, Object> getTrendData(String range) {
        Map<String, Object> result = new LinkedHashMap<>();
        List<Double> cpu = new ArrayList<>();
        List<Double> mem = new ArrayList<>();
        List<Double> disk = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        try {
            Long nodeId = db.opt("select id from nodes where node_name='local-kylin-node' order by id asc limit 1")
                    .map(r -> ((Number) r.get("id")).longValue()).orElse(null);
            if (nodeId != null) {
                Map<String, List<Double>> trends = nodeMetrics.getTrendData(nodeId, range);
                cpu.addAll(trends.getOrDefault("cpu", Collections.emptyList()));
                mem.addAll(trends.getOrDefault("memory", Collections.emptyList()));
                disk.addAll(trends.getOrDefault("disk", Collections.emptyList()));
            }
            // 基于真实采样点生成相对时间标签（不伪造数据点）
            int n = Math.max(cpu.size(), Math.max(mem.size(), disk.size()));
            for (int i = 0; i < n; i++) {
                int back = n - i;
                labels.add(back <= 1 ? "现在"
                        : back <= 60 ? back + "分钟前"
                        : back <= 1440 ? (back / 60) + "小时前"
                        : (back / 1440) + "天前");
            }
        } catch (Exception e) {
            log.warn("加载真实趋势数据失败: {}", e.getMessage());
        }
        result.put("cpu", cpu);
        result.put("mem", mem);
        result.put("disk", disk);
        result.put("labels", labels);
        result.put("source", "database");
        return result;
    }
}
