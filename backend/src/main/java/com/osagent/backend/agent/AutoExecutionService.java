package com.osagent.backend.agent;

import com.osagent.backend.service.ExecutorClient;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 自主执行服务
 * 实现低风险操作的自动执行
 */
@Slf4j
@Service
public class AutoExecutionService {

    private static final Logger log = LoggerFactory.getLogger(AutoExecutionService.class);

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ExecutorClient executor;

    @Autowired
    private KnowledgeAccumulationService knowledgeService;

    /** 是否启用自动执行 */
    private volatile boolean enabled = false;

    /** 执行策略缓存 */
    private final ConcurrentHashMap<Long, Map<String, Object>> policies = new ConcurrentHashMap<>();

    /** 风险等级定义 */
    private static final Map<String, Integer> RISK_LEVELS = Map.of(
        "low", 1,
        "medium", 2,
        "high", 3
    );

    /**
     * 初始化默认策略
     */
    public void initDefaultPolicies() {
        // 策略1：清理临时文件（低风险）
        createPolicy("清理临时文件", "当磁盘使用率超过80%时自动清理/tmp目录下超过7天的文件",
            "disk.usage > 80", "os.disk.clean_tmp", Map.of("days", 7), "low");

        // 策略2：清理日志文件（低风险）
        createPolicy("清理旧日志", "当磁盘使用率超过85%时自动清理/var/log下超过30天的日志",
            "disk.usage > 85", "os.disk.clean_logs", Map.of("days", 30), "low");

        // 策略3：重启僵尸进程（中风险）
        createPolicy("处理僵尸进程", "当发现僵尸进程时尝试重启相关服务",
            "process.zombie_count > 5", "os.process.restart_zombie", Map.of(), "medium");

        // 策略4：清理内存缓存（低风险）
        createPolicy("清理内存缓存", "当内存使用率超过90%时清理系统缓存",
            "memory.usage > 90", "os.memory.drop_caches", Map.of(), "low");
    }

    /**
     * 创建执行策略
     */
    public Long createPolicy(String name, String description, String triggerCondition,
            String actionType, Map<String, Object> actionParams, String riskLevel) {
        try {
            jdbc.update(
                "INSERT INTO auto_execution_policies (name, description, trigger_condition, action_type, action_params, risk_level, enabled) VALUES (?, ?, ?, ?, ?, ?, ?)",
                name, description, triggerCondition, actionType, toJson(actionParams), riskLevel, true);
            
            Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            log.info("创建执行策略: {} (risk={})", name, riskLevel);
            return id;
            
        } catch (Exception e) {
            log.warn("创建执行策略失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 评估并执行策略
     */
    public List<ExecutionResult> evaluateAndExecute(String nodeId, Map<String, Object> metrics) {
        List<ExecutionResult> results = new ArrayList<>();
        
        if (!enabled) {
            log.debug("自动执行未启用");
            return results;
        }
        
        try {
            // 获取所有启用的策略
            List<Map<String, Object>> activePolicies = jdbc.queryForList(
                "SELECT * FROM auto_execution_policies WHERE enabled = TRUE");
            
            for (Map<String, Object> policy : activePolicies) {
                Long policyId = ((Number) policy.get("id")).longValue();
                String name = (String) policy.get("name");
                String triggerCondition = (String) policy.get("trigger_condition");
                String riskLevel = (String) policy.get("risk_level");
                
                // 检查是否满足触发条件
                if (evaluateCondition(triggerCondition, metrics)) {
                    log.info("策略触发: {} (nodeId={}, risk={})", name, nodeId, riskLevel);
                    
                    // 检查风险等级是否允许自动执行
                    if (canAutoExecute(riskLevel)) {
                        ExecutionResult result = executePolicy(policyId, nodeId, policy);
                        results.add(result);
                    } else {
                        log.info("策略 {} 风险等级 {} 需要人工确认", name, riskLevel);
                        // TODO: 发送审批请求
                    }
                }
            }
            
        } catch (Exception e) {
            log.warn("评估执行策略失败: {}", e.getMessage());
        }
        
        return results;
    }

    /**
     * 执行策略
     */
    public ExecutionResult executePolicy(Long policyId, String nodeId, Map<String, Object> policy) {
        ExecutionResult result = new ExecutionResult();
        result.policyId = policyId;
        result.nodeId = nodeId;
        result.policyName = (String) policy.get("name");
        result.executedAt = System.currentTimeMillis();
        
        try {
            String actionType = (String) policy.get("action_type");
            String actionParamsJson = (String) policy.get("action_params");
            Map<String, Object> params = parseJson(actionParamsJson);
            
            // 执行操作
            Map<String, Object> execResult = executor.executeDirect(
                Long.parseLong(nodeId), actionType, params);
            
            result.actionTaken = actionType;
            result.success = true;
            result.result = toJson(execResult);
            
            // 更新策略统计
            jdbc.update(
                "UPDATE auto_execution_policies SET execution_count = execution_count + 1, success_count = success_count + 1, last_executed_at = NOW() WHERE id = ?",
                policyId);
            
            // 记录日志
            logExecution(policyId, nodeId, "条件满足自动触发", actionType, result.result, true);
            
            log.info("自动执行成功: {} on {}", actionType, nodeId);
            
        } catch (Exception e) {
            result.success = false;
            result.result = "执行失败: " + e.getMessage();
            
            // 更新策略统计
            jdbc.update(
                "UPDATE auto_execution_policies SET execution_count = execution_count + 1, last_executed_at = NOW() WHERE id = ?",
                policyId);
            
            // 记录日志
            logExecution(policyId, nodeId, "条件满足自动触发", 
                (String) policy.get("action_type"), result.result, false);
            
            log.warn("自动执行失败: {}", e.getMessage());
        }
        
        return result;
    }

    /**
     * 手动触发执行
     */
    public ExecutionResult manualExecute(Long policyId, String nodeId, String reason) {
        try {
            Map<String, Object> policy = jdbc.queryForMap(
                "SELECT * FROM auto_execution_policies WHERE id = ?", policyId);
            
            ExecutionResult result = executePolicy(policyId, nodeId, policy);
            result.triggerReason = reason;
            
            return result;
            
        } catch (Exception e) {
            ExecutionResult result = new ExecutionResult();
            result.policyId = policyId;
            result.nodeId = nodeId;
            result.success = false;
            result.result = "执行失败: " + e.getMessage();
            return result;
        }
    }

    /**
     * 启用/禁用自动执行
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        log.info("自动执行 enabled={}", enabled);
    }

    public boolean isEnabled() {
        return enabled;
    }

    /**
     * 启用/禁用特定策略
     */
    public void setPolicyEnabled(Long policyId, boolean enabled) {
        jdbc.update("UPDATE auto_execution_policies SET enabled = ? WHERE id = ?", enabled, policyId);
        log.info("策略 {} enabled={}", policyId, enabled);
    }

    /**
     * 获取所有策略
     */
    public List<Map<String, Object>> getAllPolicies() {
        return jdbc.queryForList("SELECT * FROM auto_execution_policies ORDER BY risk_level, name");
    }

    /**
     * 获取执行历史
     */
    public List<Map<String, Object>> getExecutionHistory(String nodeId, int limit) {
        return jdbc.queryForList(
            "SELECT * FROM auto_execution_logs WHERE node_id = ? ORDER BY executed_at DESC LIMIT ?",
            nodeId, limit);
    }

    // ========== 私有方法 ==========

    private boolean evaluateCondition(String condition, Map<String, Object> metrics) {
        try {
            // 简单条件解析: metric > value
            String[] parts = condition.split("\\s+");
            if (parts.length != 3) return false;
            
            String metric = parts[0];
            String operator = parts[1];
            double threshold = Double.parseDouble(parts[2]);
            
            // 获取指标值
            double value = getMetricValue(metrics, metric);
            
            // 比较
            return switch (operator) {
                case ">" -> value > threshold;
                case ">=" -> value >= threshold;
                case "<" -> value < threshold;
                case "<=" -> value <= threshold;
                case "==" -> Math.abs(value - threshold) < 0.01;
                default -> false;
            };
            
        } catch (Exception e) {
            log.debug("条件解析失败: {}", condition);
            return false;
        }
    }

    private double getMetricValue(Map<String, Object> metrics, String metricPath) {
        String[] parts = metricPath.split("\\.");
        Object current = metrics;
        
        for (String part : parts) {
            if (current instanceof Map) {
                current = ((Map<?, ?>) current).get(part);
            } else {
                return 0;
            }
        }
        
        if (current instanceof Number) {
            return ((Number) current).doubleValue();
        }
        return 0;
    }

    private boolean canAutoExecute(String riskLevel) {
        // 当前只允许低风险自动执行
        // 中高风险需要人工确认
        return "low".equals(riskLevel);
    }

    private void logExecution(Long policyId, String nodeId, String reason, 
            String action, String result, boolean success) {
        try {
            jdbc.update(
                "INSERT INTO auto_execution_logs (policy_id, node_id, trigger_reason, action_taken, result, success) VALUES (?, ?, ?, ?, ?, ?)",
                policyId, nodeId, reason, action, result, success);
        } catch (Exception e) {
            log.debug("记录执行日志失败: {}", e.getMessage());
        }
    }

    private String toJson(Map<String, Object> map) {
        if (map == null || map.isEmpty()) return "{}";
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : map.entrySet()) {
            if (!first) sb.append(",");
            first = false;
            sb.append("\"").append(e.getKey()).append("\":");
            Object v = e.getValue();
            if (v instanceof String) {
                sb.append("\"").append(v).append("\"");
            } else if (v instanceof Number) {
                sb.append(v);
            } else {
                sb.append("\"").append(v).append("\"");
            }
        }
        sb.append("}");
        return sb.toString();
    }

    private Map<String, Object> parseJson(String json) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (json == null || json.isEmpty() || json.equals("{}")) return result;
        try {
            json = json.trim();
            if (json.startsWith("{") && json.endsWith("}")) {
                json = json.substring(1, json.length() - 1);
                String[] parts = json.split(",");
                for (String part : parts) {
                    String[] kv = part.split(":", 2);
                    if (kv.length == 2) {
                        String key = kv[0].trim().replace("\"", "");
                        String value = kv[1].trim().replace("\"", "");
                        result.put(key, value);
                    }
                }
            }
        } catch (Exception ignored) {}
        return result;
    }

    /**
     * 执行结果
     */
    public static class ExecutionResult {
        public Long policyId;
        public String nodeId;
        public String policyName;
        public String actionTaken;
        public boolean success;
        public String result;
        public String triggerReason;
        public long executedAt;
    }
}
