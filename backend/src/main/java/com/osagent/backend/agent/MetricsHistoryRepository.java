package com.osagent.backend.agent;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.beans.factory.annotation.Autowired;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * 指标历史数据存储
 */
@Slf4j
@Repository
public class MetricsHistoryRepository {

    private static final Logger log = LoggerFactory.getLogger(MetricsHistoryRepository.class);

    @Autowired
    private JdbcTemplate jdbc;

    /**
     * 保存指标数据
     */
    public void saveMetric(String nodeId, String metricType, Map<String, Object> data) {
        try {
            String sql = "INSERT INTO metrics_history (node_id, metric_type, metric_data, collected_at) VALUES (?, ?, ?, NOW())";
            String jsonData = toJson(data);
            jdbc.update(sql, nodeId, metricType, jsonData);
        } catch (Exception e) {
            log.warn("保存指标失败: {}", e.getMessage());
        }
    }

    /**
     * 获取最近的指标数据
     */
    public List<Map<String, Object>> getRecentMetrics(String nodeId, String metricType, int limit) {
        try {
            String sql = "SELECT id, node_id, metric_type, metric_data, collected_at FROM metrics_history WHERE node_id = ? AND metric_type = ? ORDER BY collected_at DESC LIMIT ?";
            return jdbc.queryForList(sql, nodeId, metricType, limit);
        } catch (Exception e) {
            log.warn("查询指标失败: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * 获取时间范围内的指标数据
     */
    public List<Map<String, Object>> getMetricsByTimeRange(String nodeId, String metricType, long startTime, long endTime) {
        try {
            String sql = "SELECT id, node_id, metric_type, metric_data, collected_at FROM metrics_history WHERE node_id = ? AND metric_type = ? AND collected_at >= FROM_UNIXTIME(?) AND collected_at <= FROM_UNIXTIME(?) ORDER BY collected_at ASC";
            return jdbc.queryForList(sql, nodeId, metricType, startTime / 1000, endTime / 1000);
        } catch (Exception e) {
            log.warn("查询指标失败: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * 聚合查询：计算平均值、最大值、最小值
     */
    public Map<String, Double> getAggregatedMetrics(String nodeId, String metricType, String field, long startTime, long endTime) {
        Map<String, Double> result = new LinkedHashMap<>();
        try {
            // 简化实现：从最近的数据中计算
            List<Map<String, Object>> metrics = getMetricsByTimeRange(nodeId, metricType, startTime, endTime);
            if (metrics.isEmpty()) {
                return result;
            }

            List<Double> values = new ArrayList<>();
            for (Map<String, Object> m : metrics) {
                try {
                    String jsonData = (String) m.get("metric_data");
                    Map<String, Object> data = parseJson(jsonData);
                    Object val = data.get(field);
                    if (val instanceof Number) {
                        values.add(((Number) val).doubleValue());
                    }
                } catch (Exception ignored) {}
            }

            if (!values.isEmpty()) {
                result.put("avg", values.stream().mapToDouble(d -> d).average().orElse(0));
                result.put("max", values.stream().mapToDouble(d -> d).max().orElse(0));
                result.put("min", values.stream().mapToDouble(d -> d).min().orElse(0));
                result.put("count", (double) values.size());
            }
        } catch (Exception e) {
            log.warn("聚合查询失败: {}", e.getMessage());
        }
        return result;
    }

    /**
     * 清理过期数据
     */
    public int cleanOldMetrics(int retentionDays) {
        try {
            String sql = "DELETE FROM metrics_history WHERE collected_at < DATE_SUB(NOW(), INTERVAL ? DAY)";
            return jdbc.update(sql, retentionDays);
        } catch (Exception e) {
            log.warn("清理过期数据失败: {}", e.getMessage());
            return 0;
        }
    }

    private String toJson(Map<String, Object> data) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : data.entrySet()) {
            if (!first) sb.append(",");
            first = false;
            sb.append("\"").append(e.getKey()).append("\":");
            Object v = e.getValue();
            if (v instanceof String) {
                sb.append("\"").append(v.toString().replace("\"", "\\\"")).append("\"");
            } else if (v instanceof Number) {
                sb.append(v);
            } else if (v instanceof Map) {
                sb.append(toJson((Map<String, Object>) v));
            } else if (v instanceof List) {
                sb.append("[");
                List<?> list = (List<?>) v;
                boolean f = true;
                for (Object item : list) {
                    if (!f) sb.append(",");
                    f = false;
                    if (item instanceof Map) {
                        sb.append(toJson((Map<String, Object>) item));
                    } else {
                        sb.append(item);
                    }
                }
                sb.append("]");
            } else {
                sb.append("\"").append(v).append("\"");
            }
        }
        sb.append("}");
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseJson(String json) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (json == null || json.isEmpty()) return result;
        // 简化的 JSON 解析
        json = json.trim();
        if (json.startsWith("{") && json.endsWith("}")) {
            json = json.substring(1, json.length() - 1);
            String[] parts = json.split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)");
            for (String part : parts) {
                String[] kv = part.split(":", 2);
                if (kv.length == 2) {
                    String key = kv[0].trim().replace("\"", "");
                    String value = kv[1].trim();
                    if (value.startsWith("\"") && value.endsWith("\"")) {
                        result.put(key, value.substring(1, value.length() - 1));
                    } else if (value.matches("-?\\d+(\\.\\d+)?")) {
                        result.put(key, Double.parseDouble(value));
                    } else {
                        result.put(key, value);
                    }
                }
            }
        }
        return result;
    }
}
