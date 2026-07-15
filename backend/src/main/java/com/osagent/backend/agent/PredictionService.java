package com.osagent.backend.agent;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import lombok.extern.slf4j.Slf4j;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 预测服务
 * 基于历史时序数据预测未来异常
 */
@Slf4j
@Service
public class PredictionService {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MetricsHistoryRepository metricsHistory;

    /** 预测缓存 */
    private final ConcurrentHashMap<String, PredictionResult> predictions = new ConcurrentHashMap<>();

    /**
     * 预测未来指标值
     */
    public PredictionResult predict(String nodeId, String metricType, int horizonMinutes) {
        String key = nodeId + ":" + metricType;
        
        try {
            // 获取历史数据
            long endTime = System.currentTimeMillis();
            long startTime = endTime - 24 * 60 * 60 * 1000L; // 最近24小时
            
            List<Double> history = getHistoricalValues(nodeId, metricType, startTime, endTime);
            
            if (history.size() < 10) {
                log.debug("历史数据不足，无法预测: {} samples", history.size());
                return new PredictionResult(nodeId, metricType, 0, 0, 0, "insufficient_data");
            }
            
            // 使用 EWMA（指数加权移动平均）进行预测
            double[] ewmaResult = calculateEWMA(history, 0.3);
            double predictedValue = ewmaResult[0];
            double confidence = ewmaResult[1];
            
            // 使用线性回归进行趋势预测
            double trend = calculateTrend(history);
            double trendPredicted = predictedValue + trend * horizonMinutes / 60.0;
            
            // 判断是否会超过阈值
            double threshold = getThreshold(metricType);
            boolean willExceed = trendPredicted > threshold;
            
            // 计算预计超限时间
            long estimatedExceedTime = 0;
            if (trend > 0 && predictedValue < threshold) {
                double minutesToExceed = (threshold - predictedValue) / (trend / 60.0);
                if (minutesToExceed > 0 && minutesToExceed < horizonMinutes) {
                    estimatedExceedTime = System.currentTimeMillis() + (long)(minutesToExceed * 60 * 1000);
                }
            }
            
            PredictionResult result = new PredictionResult(
                nodeId, metricType, trendPredicted, confidence, estimatedExceedTime,
                willExceed ? "will_exceed" : "normal"
            );
            
            // 缓存预测结果
            predictions.put(key, result);
            
            // 保存到数据库
            savePrediction(result, horizonMinutes);
            
            return result;
            
        } catch (Exception e) {
            log.warn("预测失败: {}", e.getMessage());
            return new PredictionResult(nodeId, metricType, 0, 0, 0, "error");
        }
    }

    /**
     * 批量预测
     */
    public Map<String, PredictionResult> predictAll(String nodeId, int horizonMinutes) {
        Map<String, PredictionResult> results = new LinkedHashMap<>();
        
        results.put("cpu.usage", predict(nodeId, "cpu.usage", horizonMinutes));
        results.put("memory.usage", predict(nodeId, "memory.usage", horizonMinutes));
        results.put("disk.usage", predict(nodeId, "disk.usage", horizonMinutes));
        results.put("load.load1", predict(nodeId, "load.load1", horizonMinutes));
        
        return results;
    }

    /**
     * 获取预警预测
     */
    public List<PredictionResult> getWarningPredictions(String nodeId) {
        List<PredictionResult> warnings = new ArrayList<>();
        
        for (Map.Entry<String, PredictionResult> entry : predictions.entrySet()) {
            if (entry.getKey().startsWith(nodeId + ":") && "will_exceed".equals(entry.getValue().status)) {
                warnings.add(entry.getValue());
            }
        }
        
        return warnings;
    }

    /**
     * 获取预测准确率
     */
    public double getPredictionAccuracy(String nodeId, String metricType) {
        try {
            Double accuracy = jdbc.queryForObject(
                "SELECT prediction_accuracy FROM prediction_models WHERE node_id = ? AND metric_type = ?",
                Double.class, nodeId, metricType);
            return accuracy != null ? accuracy : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * 更新预测模型（使用实际值校准）
     */
    public void updateWithActualValue(String nodeId, String metricType, double actualValue) {
        try {
            // 获取最近的预测
            PredictionResult prediction = predictions.get(nodeId + ":" + metricType);
            
            if (prediction != null && prediction.predictedValue > 0) {
                // 计算误差
                double error = Math.abs(actualValue - prediction.predictedValue) / actualValue;
                
                // 更新预测误差记录
                jdbc.update(
                    "UPDATE predictions SET actual_value = ?, prediction_error = ? WHERE node_id = ? AND metric_type = ? AND actual_value IS NULL ORDER BY created_at DESC LIMIT 1",
                    actualValue, error, nodeId, metricType);
                
                // 更新模型准确率
                jdbc.update(
                    "UPDATE prediction_models SET prediction_accuracy = prediction_accuracy * 0.9 + ? * 0.1 WHERE node_id = ? AND metric_type = ?",
                    1 - error, nodeId, metricType);
                
                log.debug("更新预测模型: nodeId={}, metric={}, error={}", nodeId, metricType, error);
            }
        } catch (Exception e) {
            log.debug("更新预测模型失败: {}", e.getMessage());
        }
    }

    // ========== 私有方法 ==========

    private List<Double> getHistoricalValues(String nodeId, String metricType, long startTime, long endTime) {
        List<Double> values = new ArrayList<>();
        try {
            String[] parts = metricType.split("\\.");
            String type = parts[0];
            String field = parts.length > 1 ? parts[1] : "usage";
            
            List<Map<String, Object>> metrics = metricsHistory.getMetricsByTimeRange(nodeId, type, startTime, endTime);
            
            for (Map<String, Object> m : metrics) {
                try {
                    String jsonData = (String) m.get("metric_data");
                    Map<String, Object> data = parseSimpleJson(jsonData);
                    Object val = data.get(field);
                    if (val instanceof Number) {
                        values.add(((Number) val).doubleValue());
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            log.debug("获取历史数据失败: {}", e.getMessage());
        }
        return values;
    }

    /**
     * EWMA 预测
     */
    private double[] calculateEWMA(List<Double> values, double alpha) {
        if (values.isEmpty()) return new double[]{0, 0};
        
        double ewma = values.get(0);
        double sumSquaredError = 0;
        
        for (int i = 1; i < values.size(); i++) {
            double prevEwma = ewma;
            ewma = alpha * values.get(i) + (1 - alpha) * ewma;
            double error = values.get(i) - prevEwma;
            sumSquaredError += error * error;
        }
        
        // 计算置信度（基于误差方差）
        double variance = sumSquaredError / values.size();
        double confidence = Math.max(0, Math.min(1, 1 - variance / 1000));
        
        return new double[]{ewma, confidence};
    }

    /**
     * 计算趋势（简单线性回归）
     */
    private double calculateTrend(List<Double> values) {
        if (values.size() < 2) return 0;
        
        int n = values.size();
        double sumX = 0, sumY = 0, sumXY = 0, sumX2 = 0;
        
        for (int i = 0; i < n; i++) {
            sumX += i;
            sumY += values.get(i);
            sumXY += i * values.get(i);
            sumX2 += i * i;
        }
        
        double slope = (n * sumXY - sumX * sumY) / (n * sumX2 - sumX * sumX);
        return slope; // 每个时间单位的趋势
    }

    private double getThreshold(String metricType) {
        return switch (metricType) {
            case "cpu.usage" -> 80.0;
            case "memory.usage" -> 85.0;
            case "disk.usage" -> 90.0;
            case "load.load1" -> 5.0;
            default -> 80.0;
        };
    }

    private void savePrediction(PredictionResult result, int horizonMinutes) {
        try {
            jdbc.update(
                "INSERT INTO predictions (node_id, metric_type, predicted_value, confidence, predicted_for_time) VALUES (?, ?, ?, ?, DATE_ADD(NOW(), INTERVAL ? MINUTE))",
                result.nodeId, result.metricType, result.predictedValue, result.confidence, horizonMinutes);
        } catch (Exception e) {
            log.debug("保存预测失败: {}", e.getMessage());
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
     * 预测结果
     */
    public static class PredictionResult {
        public String nodeId;
        public String metricType;
        public double predictedValue;
        public double confidence;
        public long estimatedExceedTime;
        public String status; // normal, will_exceed, insufficient_data, error

        public PredictionResult(String nodeId, String metricType, double predictedValue, 
                double confidence, long estimatedExceedTime, String status) {
            this.nodeId = nodeId;
            this.metricType = metricType;
            this.predictedValue = predictedValue;
            this.confidence = confidence;
            this.estimatedExceedTime = estimatedExceedTime;
            this.status = status;
        }
        
        public boolean isWarning() {
            return "will_exceed".equals(status);
        }
        
        public String getEstimatedExceedTimeFormatted() {
            if (estimatedExceedTime <= 0) return "N/A";
            return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(estimatedExceedTime));
        }
    }
}
