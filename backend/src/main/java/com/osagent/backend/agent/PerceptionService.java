package com.osagent.backend.agent;

import com.osagent.backend.db.Db;
import com.osagent.backend.service.ExecutorClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 主动感知层 - 智能体的"眼睛和耳朵"
 *
 * 核心能力：
 * 1. 定时采集系统指标（CPU/内存/磁盘/网络/进程）- 真实数据
 * 2. 自动发现异常并触发预警 - 智能基线检测
 * 3. 维护实时健康状态
 * 4. 为自主决策提供环境上下文
 */
@Component
public class PerceptionService {

    private static final Logger log = LoggerFactory.getLogger(PerceptionService.class);

    private final Db db;
    private final ExecutorClient executor;
    private final MetricsCollector metricsCollector;
    private final MetricsHistoryRepository metricsHistory;
    private final IntelligentBaselineService baselineService;
    private final MetricsSummaryService metricsSummaryService;

    /** 本地节点ID */
    @Value("${osagent.local-node-id:local}")
    private String localNodeId;

    /** 节点ID → 最新指标快照 */
    private final ConcurrentHashMap<String, Map<String, Object>> nodeSnapshots = new ConcurrentHashMap<>();

    /** 节点ID → 健康状态 */
    private final ConcurrentHashMap<String, HealthStatus> nodeHealth = new ConcurrentHashMap<>();

    /** 是否启用主动感知（可配置） */
    private volatile boolean enabled = true;

    /** 是否启用主动模式（自动执行操作） */
    private volatile boolean proactiveMode = false;

    /** 上次执行时间 */
    private volatile long lastCollectTime = 0;

    @Autowired
    public PerceptionService(Db db, ExecutorClient executor,
            MetricsCollector metricsCollector,
            MetricsHistoryRepository metricsHistory,
            IntelligentBaselineService baselineService,
            MetricsSummaryService metricsSummaryService) {
        this.db = db;
        this.executor = executor;
        this.metricsCollector = metricsCollector;
        this.metricsHistory = metricsHistory;
        this.baselineService = baselineService;
        this.metricsSummaryService = metricsSummaryService;
    }

    @PostConstruct
  public void init() {
    // 将配置的 local-node-id 解析为数据库中真实的数值 node_id
    try {
      // 如果配置值是 "local" 或非数字，从数据库查找
      try { Long.parseLong(localNodeId); } catch (NumberFormatException e) {
        // 先按 node_name 查找
        var opt = db.opt("SELECT id FROM nodes WHERE node_name = ? AND status = 'ONLINE'", localNodeId);
        if (opt.isEmpty()) {
          opt = db.opt("SELECT id FROM nodes WHERE host = '127.0.0.1' AND status = 'ONLINE'");
        }
        if (opt.isEmpty()) {
          opt = db.opt("SELECT id FROM nodes WHERE status = 'ONLINE' ORDER BY id LIMIT 1");
        }
        if (opt.isPresent()) {
          localNodeId = String.valueOf(opt.get().get("id"));
          log.info("本地节点ID解析: {} -> {}", "local", localNodeId);
        } else {
          log.warn("未找到 ONLINE 状态的节点，使用默认 localNodeId={}", localNodeId);
        }
      }
    } catch (Exception ex) {
      log.warn("解析本地节点ID失败: {}", ex.getMessage());
    }
    log.info("PerceptionService 初始化，localNodeId={}，主动感知层已启用", localNodeId);
    // 初始化时采集一次本地指标
    collectLocalNode();
  }

    /**
     * 定时采集指标 - 每分钟执行一次
     */
    @Scheduled(fixedRate = 60000)
    public void scheduledCollection() {
        if (!enabled)
            return;
        try {
            // 采集本地节点指标
            collectLocalNode();

            // 采集远程节点指标
            collectRemoteNodes();

            // 更新基线
            updateBaselines();

        } catch (Exception e) {
            log.warn("定时采集失败: {}", e.getMessage());
        }
    }

    /**
     * 采集本地节点指标 - 使用 OSHI 获取真实数据
     */
    public void collectLocalNode() {
        try {
            String nodeId = localNodeId;

            // 使用 MetricsCollector 采集真实系统指标
            Map<String, Object> metrics = metricsCollector.collectAllMetrics(nodeId);

            // 保存快照
            nodeSnapshots.put(nodeId, metrics);

            // 保存到历史数据库
            saveMetricsToHistory(nodeId, metrics);

            // 智能异常检测
            List<IntelligentBaselineService.AnomalyResult> anomalies = baselineService.detectAnomalies(nodeId, metrics);

            // 更新健康状态
            HealthStatus health = calculateHealth(anomalies);
            nodeHealth.put(nodeId, health);

            // 处理异常
            for (IntelligentBaselineService.AnomalyResult anomaly : anomalies) {
                if (anomaly.isAnomaly) {
                    handleAnomaly(anomaly);
                }
            }

            lastCollectTime = System.currentTimeMillis();
            log.debug("本地节点指标采集完成: CPU={}%, MEM={}%, DISK={}%",
                    getMetricValue(metrics, "cpu.usage"),
                    getMetricValue(metrics, "memory.usage"),
                    getMetricValue(metrics, "disk.usage"));

        } catch (Exception e) {
            log.warn("本地节点指标采集失败: {}", e.getMessage());
        }
    }

    /**
     * 采集远程节点指标
     */
    public void collectRemoteNodes() {
        try {
            List<Map<String, Object>> nodes = db.list(
                    "SELECT id, node_name, host FROM nodes WHERE status = 'ONLINE'");

            for (Map<String, Object> node : nodes) {
                String nodeId = String.valueOf(node.get("id"));
                try {
                    collectRemoteNode(nodeId);
                } catch (Exception e) {
                    log.debug("远程节点 {} 采集失败: {}", nodeId, e.getMessage());
                }
            }
        } catch (Exception e) {
            log.debug("获取远程节点列表失败: {}", e.getMessage());
        }
    }

    /**
     * 采集单个远程节点
     */
    public void collectRemoteNode(String nodeId) {
        try {
            // 通过 Executor 执行远程命令获取指标
            Map<String, Object> diskUsage = executor.executeDirect(Long.parseLong(nodeId), "os.disk.usage", Map.of());
            Map<String, Object> memInfo = executor.executeDirect(Long.parseLong(nodeId), "os.memory.info", Map.of());
            Map<String, Object> loadAvg = executor.executeDirect(Long.parseLong(nodeId), "os.system.load", Map.of());

            // 构建指标数据
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("nodeId", nodeId);
            metrics.put("timestamp", System.currentTimeMillis());

            // CPU/负载
            Map<String, Object> cpu = new LinkedHashMap<>();
            cpu.put("usage", extractLoadAvg(loadAvg) * 10); // 简化估算
            metrics.put("cpu", cpu);

            // 内存
            Map<String, Object> memory = new LinkedHashMap<>();
            memory.put("usage", extractMemUsage(memInfo));
            metrics.put("memory", memory);

            // 磁盘
            Map<String, Object> disk = new LinkedHashMap<>();
            disk.put("usage", extractDiskUsage(diskUsage));
            metrics.put("disk", disk);

            // 保存快照
            nodeSnapshots.put(nodeId, metrics);

            // 保存历史
            saveMetricsToHistory(nodeId, metrics);

            // 异常检测
            List<IntelligentBaselineService.AnomalyResult> anomalies = baselineService.detectAnomalies(nodeId, metrics);

            // 更新健康状态
            HealthStatus health = calculateHealth(anomalies);
            nodeHealth.put(nodeId, health);

        } catch (Exception e) {
            log.debug("远程节点 {} 采集失败: {}", nodeId, e.getMessage());
            nodeHealth.put(nodeId, new HealthStatus("UNKNOWN", "采集失败: " + e.getMessage(), 0.0));
        }
    }

    /**
     * 保存指标到历史数据库
     */
    private void saveMetricsToHistory(String nodeId, Map<String, Object> metrics) {
        try {
            // 使用批量写入服务，减少数据库IO
            if (metrics.containsKey("cpu")) {
                metricsSummaryService.addMetric(nodeId, "cpu", (Map<String, Object>) metrics.get("cpu"));
            }
            if (metrics.containsKey("memory")) {
                metricsSummaryService.addMetric(nodeId, "memory", (Map<String, Object>) metrics.get("memory"));
            }
            if (metrics.containsKey("disk")) {
                metricsSummaryService.addMetric(nodeId, "disk", (Map<String, Object>) metrics.get("disk"));
            }
            if (metrics.containsKey("network")) {
                metricsSummaryService.addMetric(nodeId, "network", (Map<String, Object>) metrics.get("network"));
            }
            if (metrics.containsKey("load")) {
                metricsSummaryService.addMetric(nodeId, "load", (Map<String, Object>) metrics.get("load"));
            }
        } catch (Exception e) {
            log.debug("保存指标历史失败: {}", e.getMessage());
        }
    }

    /**
     * 更新基线
     */
    private void updateBaselines() {
        for (String nodeId : nodeSnapshots.keySet()) {
            baselineService.updateBaseline(nodeId, "cpu.usage");
            baselineService.updateBaseline(nodeId, "memory.usage");
            baselineService.updateBaseline(nodeId, "disk.usage");
            baselineService.updateBaseline(nodeId, "load.load1");
        }
    }

    /**
     * 处理异常
     */
    private void handleAnomaly(IntelligentBaselineService.AnomalyResult anomaly) {
        log.warn("检测到异常: nodeId={}, metric={}, value={}, baseline={}, severity={}",
                anomaly.nodeId, anomaly.metricName, anomaly.currentValue,
                anomaly.baselineValue, anomaly.severity);

        // 记录异常事件
        baselineService.recordAnomaly(anomaly);

        // 发送通知
        try {
            db.insert("""
                    INSERT INTO notifications (user_id, type, title, content, severity, related_type, related_id)
                    VALUES (0, 'ANOMALY_ALERT', ?, ?, ?, 'node', ?)
                    """,
                    "节点 " + anomaly.nodeId + " 异常告警",
                    anomaly.metricName + ": " + anomaly.reason + " (当前值: " +
                            String.format("%.2f", anomaly.currentValue) + ", 基线: " +
                            String.format("%.2f", anomaly.baselineValue) + ")",
                    "critical".equals(anomaly.severity) ? "HIGH" : "MEDIUM",
                    anomaly.nodeId);
        } catch (Exception ignored) {
        }

        // 如果启用主动模式，触发自动处理
        if (proactiveMode && "critical".equals(anomaly.severity)) {
            triggerAutoRemediation(anomaly);
        }
    }

    /**
     * 触发自动修复
     */
    private void triggerAutoRemediation(IntelligentBaselineService.AnomalyResult anomaly) {
        log.info("触发自动修复: nodeId={}, metric={}", anomaly.nodeId, anomaly.metricName);

        // TODO: 根据异常类型执行自动修复操作
        // 例如：CPU 过高 -> 重启高占用进程
        // 磁盘满 -> 清理日志文件
        // 内存不足 -> 清理缓存
    }

    /**
     * 计算健康状态
     */
    private HealthStatus calculateHealth(List<IntelligentBaselineService.AnomalyResult> anomalies) {
        if (anomalies.isEmpty()) {
            return new HealthStatus("HEALTHY", "所有指标正常", 1.0);
        }

        long criticalCount = anomalies.stream().filter(a -> "critical".equals(a.severity)).count();
        long warningCount = anomalies.stream().filter(a -> "warning".equals(a.severity)).count();

        if (criticalCount > 0) {
            return new HealthStatus("CRITICAL", "发现 " + criticalCount + " 个严重异常", 0.3);
        } else if (warningCount > 0) {
            return new HealthStatus("WARNING", "发现 " + warningCount + " 个警告", 0.7);
        }

        return new HealthStatus("HEALTHY", "指标正常", 1.0);
    }

    // ==================== 辅助方法 ====================

    private double getMetricValue(Map<String, Object> metrics, String path) {
        String[] parts = path.split("\\.");
        Object current = metrics;
        for (String part : parts) {
            if (current instanceof Map) {
                current = ((Map<?, ?>) current).get(part);
            } else {
                return 0.0;
            }
        }
        if (current instanceof Number) {
            return ((Number) current).doubleValue();
        }
        return 0.0;
    }

    private double extractDiskUsage(Map<String, Object> result) {
        try {
            String stdout = String.valueOf(result.getOrDefault("stdout", ""));
            for (String line : stdout.lines().toList()) {
                if (line.contains("/dev/") && (line.contains("/ ") || line.contains("/var "))) {
                    String[] parts = line.split("\\s+");
                    if (parts.length >= 5) {
                        return Double.parseDouble(parts[4].replace("%", ""));
                    }
                }
            }
            return 0.0;
        } catch (Exception e) {
            return 0.0;
        }
    }

    private double extractMemUsage(Map<String, Object> result) {
        try {
            String stdout = String.valueOf(result.getOrDefault("stdout", ""));
            for (String line : stdout.lines().toList()) {
                if (line.contains("Mem:")) {
                    String[] parts = line.split("\\s+");
                    if (parts.length >= 3) {
                        long total = Long.parseLong(parts[1]);
                        long available = Long.parseLong(parts[2]);
                        return total > 0 ? (total - available) * 100.0 / total : 0;
                    }
                }
            }
            return 0.0;
        } catch (Exception e) {
            return 0.0;
        }
    }

    private double extractLoadAvg(Map<String, Object> result) {
        try {
            String stdout = String.valueOf(result.getOrDefault("stdout", ""));
            String[] parts = stdout.trim().split("\\s+");
            return Double.parseDouble(parts[0]);
        } catch (Exception e) {
            return 0.0;
        }
    }

    // ==================== 对外查询接口 ====================

    /** 获取节点最新快照 */
    public Map<String, Object> getSnapshot(String nodeId) {
        return nodeSnapshots.getOrDefault(nodeId, Collections.emptyMap());
    }

    /** 获取本地节点快照 */
    public Map<String, Object> getLocalSnapshot() {
        return nodeSnapshots.getOrDefault(localNodeId, Collections.emptyMap());
    }

    /** 获取节点健康状态 */
    public HealthStatus getHealth(String nodeId) {
        return nodeHealth.getOrDefault(nodeId, new HealthStatus("UNKNOWN", "未知", 0.0));
    }

    /** 获取所有节点健康状态 */
    public Map<String, HealthStatus> getAllHealth() {
        return new HashMap<>(nodeHealth);
    }

    /** 获取活跃异常 */
    public List<Map<String, Object>> getActiveAnomalies(String nodeId) {
        return baselineService.getActiveAnomalies(nodeId);
    }

    /** 获取历史指标 */
    public List<Map<String, Object>> getHistoricalMetrics(String nodeId, String metricType, int limit) {
        return metricsHistory.getRecentMetrics(nodeId, metricType, limit);
    }

    /** 启用/禁用主动感知 */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        log.info("主动感知层 enabled={}", enabled);
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** 设置主动模式 */
    public void setProactiveMode(boolean proactive) {
        this.proactiveMode = proactive;
        log.info("主动模式 proactiveMode={}", proactive);
    }

    public boolean isProactiveMode() {
        return proactiveMode;
    }

    /** 获取系统信息 */
    public Map<String, Object> getSystemInfo() {
        return metricsCollector.getSystemInfo();
    }

    /** 手动触发采集 */
    public void triggerCollection(String nodeId) {
        if (nodeId == null || localNodeId.equals(nodeId)) {
            collectLocalNode();
        } else {
            collectRemoteNode(nodeId);
        }
    }

    /** 获取上次采集时间 */
    public long getLastCollectTime() {
        return lastCollectTime;
    }

    // ==================== 数据模型 ====================

    public record HealthStatus(
            String status, // HEALTHY / WARNING / CRITICAL / UNKNOWN
            String reason,
            double score // 0.0 ~ 1.0，1.0 表示完全健康
    ) {
    }
}
