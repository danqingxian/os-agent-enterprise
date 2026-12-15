package com.osagent.backend.agent;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * 智能基线服务
 * 基于历史数据建立动态阈值，实现真正的异常检测
 */
@Slf4j
@Service
public class IntelligentBaselineService {

    private static final Logger log = LoggerFactory.getLogger(IntelligentBaselineService.class);

    @Autowired
    private JdbcTemplate jdbc;

    // 默认阈值配置
    private static final Map<String, Double> DEFAULT_THRESHOLDS = Map.of(
        "cpu.usage", 80.0,
        "memory.usage", 85.0,
        "disk.usage", 90.0,
        "load.load1", 5.0
    );

    /**
     * 更新基线：基于历史数据计算动态阈值
     */
    public void updateBaseline(String nodeId, String metricName) {
        try {
            // 获取最近7天的数据
            long endTime = System.currentTimeMillis();
            long startTime = endTime - 7 * 24 * 60 * 60 * 1000L;
            
            List<Double> values = getHistoricalValues(nodeId, metricName, startTime, endTime);
            
            if (values.size() < 10) {
                log.debug("样本数量不足，使用默认阈值: {} - {}", nodeId, metricName);
                return;
            }
            
            // 计算统计数据
            double mean = calculateMean(values);
            double stdDev = calculateStdDev(values, mean);
            
            // 保存基线
            saveBaseline(nodeId, metricName, mean, stdDev, values.size());
            
            log.info("基线更新: {} - {} = {} ± {} (样本: {})", nodeId, metricName, 
                Math.round(mean * 100) / 100.0, Math.round(stdDev * 100) / 100.0, values.size());
            
        } catch (Exception e) {
            log.warn("更新基线失败: {} - {}", metricName, e.getMessage());
        }
    }

    /**
     * 检测异常：基于动态阈值判断当前值是否异常
     */
    public AnomalyResult detectAnomaly(String nodeId, String metricName, double currentValue) {
        AnomalyResult result = new AnomalyResult();
        result.nodeId = nodeId;
        result.metricName = metricName;
        result.currentValue = currentValue;
        
        try {
            // 获取基线
            Map<String, Object> baseline = getBaseline(nodeId, metricName);
            
            if (baseline.isEmpty()) {
                // 没有基线，使用默认阈值
                double defaultThreshold = DEFAULT_THRESHOLDS.getOrDefault(metricName, 80.0);
                result.baselineValue = defaultThreshold;
                result.isAnomaly = currentValue > defaultThreshold;
                result.severity = currentValue > defaultThreshold * 1.2 ? "critical" : "warning";
                result.deviation = ((currentValue - defaultThreshold) / defaultThreshold) * 100;
                result.reason = "超过默认阈值";
            } else {
                // 使用动态阈值
                double mean = (Double) baseline.get("baseline_value");
                double stdDev = (Double) baseline.get("std_deviation");
                
                result.baselineValue = mean;
                
                // 使用 3-sigma 原则：超过 3 倍标准差视为异常
                double threshold = mean + 3 * stdDev;
                result.isAnomaly = currentValue > threshold;
                
                // 计算偏离程度
                result.deviation = stdDev > 0 ? ((currentValue - mean) / stdDev) : 0;
                
                // 判断严重程度
                if (currentValue > mean + 4 * stdDev) {
                    result.severity = "critical";
                    result.reason = "严重偏离基线 (4σ)";
                } else if (currentValue > mean + 3 * stdDev) {
                    result.severity = "critical";
                    result.reason = "显著偏离基线 (3σ)";
                } else if (currentValue > mean + 2 * stdDev) {
                    result.severity = "warning";
                    result.reason = "偏离基线 (2σ)";
                } else {
                    result.severity = "normal";
                    result.reason = "正常范围";
                }
            }
            
        } catch (Exception e) {
            log.warn("异常检测失败: {}", e.getMessage());
            result.isAnomaly = false;
            result.severity = "unknown";
            result.reason = "检测失败: " + e.getMessage();
        }
        
        return result;
    }

    /**
     * 批量检测异常
     */
    public List<AnomalyResult> detectAnomalies(String nodeId, Map<String, Object> metrics) {
        List<AnomalyResult> results = new ArrayList<>();
        
        // CPU
        if (metrics.containsKey("cpu")) {
            Map<String, Object> cpu = (Map<String, Object>) metrics.get("cpu");
            if (cpu.containsKey("usage")) {
                results.add(detectAnomaly(nodeId, "cpu.usage", ((Number) cpu.get("usage")).doubleValue()));
            }
        }
        
        // 内存
        if (metrics.containsKey("memory")) {
            Map<String, Object> mem = (Map<String, Object>) metrics.get("memory");
            if (mem.containsKey("usage")) {
                results.add(detectAnomaly(nodeId, "memory.usage", ((Number) mem.get("usage")).doubleValue()));
            }
        }
        
        // 磁盘
        if (metrics.containsKey("disk")) {
            Map<String, Object> disk = (Map<String, Object>) metrics.get("disk");
            if (disk.containsKey("usage")) {
                results.add(detectAnomaly(nodeId, "disk.usage", ((Number) disk.get("usage")).doubleValue()));
            }
        }
        
        // 负载
        if (metrics.containsKey("load")) {
            Map<String, Object> load = (Map<String, Object>) metrics.get("load");
            if (load.containsKey("load1")) {
                results.add(detectAnomaly(nodeId, "load.load1", ((Number) load.get("load1")).doubleValue()));
            }
        }
        
        return results;
    }

    /**
     * 记录异常事件
     */
    public void recordAnomaly(AnomalyResult anomaly) {
        try {
            String sql = "INSERT INTO anomaly_events (node_id, metric_type, metric_name, current_value, baseline_value, deviation, severity, status, detected_at) VALUES (?, ?, ?, ?, ?, ?, ?, 'active', NOW())";
            jdbc.update(sql, anomaly.nodeId, anomaly.metricName.split("\\.")[0], anomaly.metricName, 
                anomaly.currentValue, anomaly.baselineValue, anomaly.deviation, anomaly.severity);
        } catch (Exception e) {
            log.warn("记录异常事件失败: {}", e.getMessage());
        }
    }

    /**
     * 获取活跃异常
     */
    public List<Map<String, Object>> getActiveAnomalies(String nodeId) {
        try {
            String sql = "SELECT * FROM anomaly_events WHERE node_id = ? AND status = 'active' ORDER BY detected_at DESC";
            return jdbc.queryForList(sql, nodeId);
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    // ========== 私有方法 ==========

    private List<Double> getHistoricalValues(String nodeId, String metricName, long startTime, long endTime) {
        List<Double> values = new ArrayList<>();
        try {
            String[] parts = metricName.split("\\.");
            String metricType = parts[0];
            String field = parts.length > 1 ? parts[1] : "usage";
            
            // 直接用 MySQL JSON_EXTRACT 取值，避免 Java 侧解析 JSON
            String sql = "SELECT CAST(JSON_EXTRACT(metric_data, CONCAT('$.', ?)) AS DOUBLE) as val " +
                         "FROM metrics_history " +
                         "WHERE node_id = ? AND metric_type = ? " +
                         "AND collected_at >= FROM_UNIXTIME(?) AND collected_at <= FROM_UNIXTIME(?) " +
                         "ORDER BY collected_at ASC";
            List<Map<String, Object>> rows = jdbc.queryForList(sql, field, nodeId, metricType, startTime / 1000, endTime / 1000);
            for (Map<String, Object> row : rows) {
                Object val = row.get("val");
                if (val instanceof Number) {
                    values.add(((Number) val).doubleValue());
                }
            }
        } catch (Exception e) {
            log.warn("获取历史数据失败: {}", e.getMessage());
        }
        return values;
    }

    // parseSimpleJson 保留空实现，防止编译错误（实际实现在后）
    private double calculateMean(List<Double> values) {
        return values.stream().mapToDouble(d -> d).average().orElse(0);
    }

    private double calculateStdDev(List<Double> values, double mean) {
        double variance = values.stream()
            .mapToDouble(d -> Math.pow(d - mean, 2))
            .average().orElse(0);
        return Math.sqrt(variance);
    }

    private void saveBaseline(String nodeId, String metricName, double mean, double stdDev, int sampleCount) {
        try {
            String sql = "INSERT INTO metric_baseline (node_id, metric_name, baseline_value, std_deviation, sample_count, last_updated) VALUES (?, ?, ?, ?, ?, NOW()) ON DUPLICATE KEY UPDATE baseline_value = ?, std_deviation = ?, sample_count = ?, last_updated = NOW()";
            jdbc.update(sql, nodeId, metricName, mean, stdDev, sampleCount, mean, stdDev, sampleCount);
        } catch (Exception e) {
            log.warn("保存基线失败: {}", e.getMessage());
        }
    }

    private Map<String, Object> getBaseline(String nodeId, String metricName) {
        try {
            String sql = "SELECT baseline_value, std_deviation, sample_count FROM metric_baseline WHERE node_id = ? AND metric_name = ?";
            return jdbc.queryForMap(sql, nodeId, metricName);
        } catch (Exception e) {
            return Collections.emptyMap();
        }
    }

    private Map<String, Object> parseSimpleJson(String json) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (json == null || json.isEmpty()) return result;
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

    /**
     * 异常检测结果
     */
    public static class AnomalyResult {
        public String nodeId;
        public String metricName;
        public double currentValue;
        public double baselineValue;
        public double deviation;
        public boolean isAnomaly;
        public String severity; // normal, warning, critical
        public String reason;
    }
}
