package com.osagent.backend.agent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 异常检测器 - 智能体的"嗅觉"
 *
 * 核心能力：
 * 1. 基于阈值的规则检测
 * 2. 基于历史基线的动态检测
 * 3. 多指标关联异常识别
 */
@Component
public class AnomalyDetector {

    private static final Logger log = LoggerFactory.getLogger(AnomalyDetector.class);

    /** 异常类型 */
    public enum AnomalyType {
        HIGH_DISK_USAGE("磁盘使用率过高", 0.3),
        HIGH_MEM_USAGE("内存使用率过高", 0.3),
        HIGH_LOAD("系统负载过高", 0.25),
        HIGH_PROCESS_COUNT("进程数过多", 0.15),
        HIGH_CONNECTIONS("网络连接数过多", 0.2),
        RAPID_CHANGE("指标快速变化", 0.2),
        COMBINED("多指标联合异常", 0.4);

        private final String label;
        private final double baseSeverity;

        AnomalyType(String label, double baseSeverity) {
            this.label = label;
            this.baseSeverity = baseSeverity;
        }

        public String label() { return label; }
        public double baseSeverity() { return baseSeverity; }
    }

    /** 单条异常记录 */
    public record Anomaly(
        AnomalyType type,
        String message,
        double value,
        double severity,
        Map<String, Object> context
    ) {}

    /** 阈值配置 */
    private final Map<String, ThresholdConfig> thresholds = new ConcurrentHashMap<>(Map.of(
        "diskUsagePct", new ThresholdConfig(80.0, 95.0),   // 警告 / 严重
        "memUsagePct", new ThresholdConfig(85.0, 95.0),
        "loadAvg", new ThresholdConfig(2.0, 4.0),         // 按 CPU 核数动态调整
        "processCount", new ThresholdConfig(500, 1000),
        "establishedConn", new ThresholdConfig(1000, 5000)
    ));

    /** 历史基线缓存 (nodeId -> 历史统计) */
    private final ConcurrentHashMap<Long, Baseline> baselines = new ConcurrentHashMap<>();

    public AnomalyDetector() {
        // 默认构造函数
    }

    /** 动态更新阈值 — 由 SelfOptimizer 闭环调用 */
    public void setThreshold(String metric, double warning, double critical) {
        thresholds.put(metric, new ThresholdConfig(warning, critical));
        log.info("动态更新阈值: metric={} warning={} critical={}", metric, warning, critical);
    }

    /** 获取当前阈值配置（用于监控面板） */
    public Map<String, Map<String, Double>> getThresholds() {
        Map<String, Map<String, Double>> result = new LinkedHashMap<>();
        for (var entry : thresholds.entrySet()) {
            result.put(entry.getKey(), Map.of(
                "warning", entry.getValue().warning,
                "critical", entry.getValue().critical
            ));
        }
        return result;
    }

    /**
     * 检测单节点指标异常
     */
    public List<Anomaly> detect(Long nodeId, NodeSnapshot snapshot) {
        List<Anomaly> anomalies = new ArrayList<>();

        // 1. 阈值检测
        anomalies.addAll(checkThresholds(nodeId, snapshot));

        // 2. 基线异常检测（如果历史数据足够）
        anomalies.addAll(checkBaseline(nodeId, snapshot));

        // 3. 快速变化检测
        anomalies.addAll(checkRapidChange(nodeId, snapshot));

        // 4. 多指标联合检测
        anomalies.addAll(checkCombined(snapshot));

        // 去重 & 合并
        return mergeAnomalies(anomalies);
    }

    /**
     * 阈值检测
     */
    private List<Anomaly> checkThresholds(Long nodeId, NodeSnapshot snapshot) {
        List<Anomaly> anomalies = new ArrayList<>();

        // 磁盘使用率
        double disk = snapshot.diskUsagePct();
        if (disk >= thresholds.get("diskUsagePct").critical) {
            anomalies.add(new Anomaly(AnomalyType.HIGH_DISK_USAGE,
                "磁盘使用率 " + String.format("%.1f", disk) + "% 超过严重阈值 " + thresholds.get("diskUsagePct").critical + "%",
                disk, 0.9, Map.of("metric", "diskUsagePct")));
        } else if (disk >= thresholds.get("diskUsagePct").warning) {
            anomalies.add(new Anomaly(AnomalyType.HIGH_DISK_USAGE,
                "磁盘使用率 " + String.format("%.1f", disk) + "% 超过警告阈值 " + thresholds.get("diskUsagePct").warning + "%",
                disk, 0.5, Map.of("metric", "diskUsagePct")));
        }

        // 内存使用率
        double mem = snapshot.memUsagePct();
        if (mem >= thresholds.get("memUsagePct").critical) {
            anomalies.add(new Anomaly(AnomalyType.HIGH_MEM_USAGE,
                "内存使用率 " + String.format("%.1f", mem) + "% 超过严重阈值",
                mem, 0.9, Map.of("metric", "memUsagePct")));
        } else if (mem >= thresholds.get("memUsagePct").warning) {
            anomalies.add(new Anomaly(AnomalyType.HIGH_MEM_USAGE,
                "内存使用率 " + String.format("%.1f", mem) + "% 超过警告阈值",
                mem, 0.5, Map.of("metric", "memUsagePct")));
        }

        // 负载（考虑 CPU 核数）
        double load = snapshot.loadAvg();
        ThresholdConfig loadCfg = thresholds.get("loadAvg");
        if (load >= loadCfg.critical) {
            anomalies.add(new Anomaly(AnomalyType.HIGH_LOAD,
                "系统负载 " + load + " 超过严重阈值",
                load, 0.8, Map.of("metric", "loadAvg")));
        } else if (load >= loadCfg.warning) {
            anomalies.add(new Anomaly(AnomalyType.HIGH_LOAD,
                "系统负载 " + load + " 超过警告阈值",
                load, 0.4, Map.of("metric", "loadAvg")));
        }

        // 进程数
        int procCount = snapshot.processCount();
        ThresholdConfig procCfg = thresholds.get("processCount");
        if (procCount >= procCfg.critical) {
            anomalies.add(new Anomaly(AnomalyType.HIGH_PROCESS_COUNT,
                "进程数 " + procCount + " 超过严重阈值",
                procCount, 0.6, Map.of("metric", "processCount")));
        } else if (procCount >= procCfg.warning) {
            anomalies.add(new Anomaly(AnomalyType.HIGH_PROCESS_COUNT,
                "进程数 " + procCount + " 超过警告阈值",
                procCount, 0.3, Map.of("metric", "processCount")));
        }

        // 网络连接数
        int conn = snapshot.establishedConn();
        ThresholdConfig connCfg = thresholds.get("establishedConn");
        if (conn >= connCfg.critical) {
            anomalies.add(new Anomaly(AnomalyType.HIGH_CONNECTIONS,
                "ESTABLISHED 连接数 " + conn + " 超过严重阈值",
                conn, 0.6, Map.of("metric", "establishedConn")));
        } else if (conn >= connCfg.warning) {
            anomalies.add(new Anomaly(AnomalyType.HIGH_CONNECTIONS,
                "ESTABLISHED 连接数 " + conn + " 超过警告阈值",
                conn, 0.3, Map.of("metric", "establishedConn")));
        }

        return anomalies;
    }

    /**
     * 基线异常检测 - 基于历史数据判断是否偏离正常范围
     */
    private List<Anomaly> checkBaseline(Long nodeId, NodeSnapshot snapshot) {
        List<Anomaly> anomalies = new ArrayList<>();

        Baseline baseline = baselines.get(nodeId);
        if (baseline == null || baseline.count() < 10) {
            // 历史数据不足，先更新基线
            updateBaseline(nodeId, snapshot);
            return anomalies;
        }

        // 检查磁盘使用率是否偏离基线
        double diskZScore = zScore(snapshot.diskUsagePct(), baseline.diskMean(), baseline.diskStd());
        if (Math.abs(diskZScore) > 2.5) {
            anomalies.add(new Anomaly(AnomalyType.HIGH_DISK_USAGE,
                "磁盘使用率偏离历史基线，当前 " + String.format("%.1f", snapshot.diskUsagePct()) + "%，历史均值 " + String.format("%.1f", baseline.diskMean()) + "%",
                snapshot.diskUsagePct(), Math.min(Math.abs(diskZScore) * 0.2, 0.8), Map.of("zScore", diskZScore)));
        }

        // 检查内存使用率
        double memZScore = zScore(snapshot.memUsagePct(), baseline.memMean(), baseline.memStd());
        if (Math.abs(memZScore) > 2.5) {
            anomalies.add(new Anomaly(AnomalyType.HIGH_MEM_USAGE,
                "内存使用率偏离历史基线，当前 " + String.format("%.1f", snapshot.memUsagePct()) + "%，历史均值 " + String.format("%.1f", baseline.memMean()) + "%",
                snapshot.memUsagePct(), Math.min(Math.abs(memZScore) * 0.2, 0.8), Map.of("zScore", memZScore)));
        }

        return anomalies;
    }

    /**
     * 快速变化检测 - 检测短时间内指标的剧烈变化
     */
    private List<Anomaly> checkRapidChange(Long nodeId, NodeSnapshot snapshot) {
        List<Anomaly> anomalies = new ArrayList<>();

        Baseline baseline = baselines.get(nodeId);
        if (baseline == null) return anomalies;

        // 检测磁盘使用率快速上升（5分钟内变化 > 10%）
        double diskChange = snapshot.diskUsagePct() - baseline.lastDiskUsage();
        if (diskChange > 10) {
            anomalies.add(new Anomaly(AnomalyType.RAPID_CHANGE,
                "磁盘使用率快速上升 " + String.format("%.1f", diskChange) + "%（5分钟内）",
                diskChange, Math.min(diskChange * 0.05, 0.8), Map.of("change", diskChange)));
        }

        // 检测内存快速上升
        double memChange = snapshot.memUsagePct() - baseline.lastMemUsage();
        if (memChange > 15) {
            anomalies.add(new Anomaly(AnomalyType.RAPID_CHANGE,
                "内存使用率快速上升 " + String.format("%.1f", memChange) + "%（5分钟内）",
                memChange, Math.min(memChange * 0.04, 0.8), Map.of("change", memChange)));
        }

        return anomalies;
    }

    /**
     * 多指标联合异常检测
     */
    private List<Anomaly> checkCombined(NodeSnapshot snapshot) {
        List<Anomaly> anomalies = new ArrayList<>();

        // 多个指标同时接近阈值 = 联合异常
        int nearThresholdCount = 0;
        if (snapshot.diskUsagePct() > 70) nearThresholdCount++;
        if (snapshot.memUsagePct() > 75) nearThresholdCount++;
        if (snapshot.loadAvg() > 1.5) nearThresholdCount++;

        if (nearThresholdCount >= 3) {
            anomalies.add(new Anomaly(AnomalyType.COMBINED,
                "多指标联合异常：磁盘 " + String.format("%.1f", snapshot.diskUsagePct()) + "%，内存 " + String.format("%.1f", snapshot.memUsagePct()) + "%，负载 " + snapshot.loadAvg(),
                0.8, 0.7, Map.of(
                    "disk", snapshot.diskUsagePct(),
                    "mem", snapshot.memUsagePct(),
                    "load", snapshot.loadAvg()
                )));
        }

        return anomalies;
    }

    /**
     * 更新历史基线（移动平均）
     */
    public void updateBaseline(Long nodeId, NodeSnapshot snapshot) {
        baselines.compute(nodeId, (k, existing) -> {
            if (existing == null) {
                return new Baseline(
                    snapshot.diskUsagePct(), snapshot.diskUsagePct(), 0,
                    snapshot.memUsagePct(), snapshot.memUsagePct(), 0,
                    snapshot.diskUsagePct(), snapshot.memUsagePct(),
                    1
                );
            } else {
                // 增量更新移动平均
                int n = existing.count();
                double newDiskMean = (existing.diskMean() * n + snapshot.diskUsagePct()) / (n + 1);
                double newMemMean = (existing.memMean() * n + snapshot.memUsagePct()) / (n + 1);

                // 简单标准差估算
                double newDiskStd = Math.sqrt(
                    (existing.diskStd() * existing.diskStd() * n
                        + (snapshot.diskUsagePct() - newDiskMean) * (snapshot.diskUsagePct() - newDiskMean))
                        / (n + 1)
                );
                double newMemStd = Math.sqrt(
                    (existing.memStd() * existing.memStd() * n
                        + (snapshot.memUsagePct() - newMemMean) * (snapshot.memUsagePct() - newMemMean))
                        / (n + 1)
                );

                return new Baseline(
                    newDiskMean, newDiskStd, existing.count() + 1,
                    newMemMean, newMemStd, existing.count() + 1,
                    snapshot.diskUsagePct(), snapshot.memUsagePct(),
                    existing.count() + 1
                );
            }
        });
    }

    /**
     * Z-Score 计算
     */
    private double zScore(double value, double mean, double std) {
        if (std < 0.1) return 0; // 标准差太小，视为无变化
        return (value - mean) / std;
    }

    /**
     * 去重 & 合并异常
     */
    private List<Anomaly> mergeAnomalies(List<Anomaly> anomalies) {
        Map<AnomalyType, Anomaly> merged = new LinkedHashMap<>();
        for (Anomaly a : anomalies) {
            Anomaly existing = merged.get(a.type());
            if (existing == null || a.severity() > existing.severity()) {
                merged.put(a.type(), a);
            }
        }
        return new ArrayList<>(merged.values());
    }

    // ==================== 内部数据模型 ====================

    private record ThresholdConfig(double warning, double critical) {}

    private record NodeSnapshot(
        double diskUsagePct,
        double memUsagePct,
        double loadAvg,
        int processCount,
        int establishedConn
    ) {}

    private record Baseline(
        double diskMean, double diskStd, int diskCount,
        double memMean, double memStd, int memCount,
        double lastDiskUsage, double lastMemUsage,
        int count
    ) {}
}
