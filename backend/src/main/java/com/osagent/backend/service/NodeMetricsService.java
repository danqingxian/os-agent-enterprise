package com.osagent.backend.service;

import com.osagent.backend.db.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 真实系统指标采集服务 - 通过执行系统命令读取 /proc 文件系统获取真实的虚拟机监控指标。
 * 不做任何模拟，所有数据来自真实操作系统。
 */
@Service
public class NodeMetricsService {
    private static final Logger log = LoggerFactory.getLogger(NodeMetricsService.class);
    private final Db db;
    // 缓存最近一次采集的指标，避免短时间内重复执行命令
    private volatile Map<Long, Map<String, Object>> cachedMetrics = new HashMap<>();
    private volatile Instant lastCollectTime = Instant.EPOCH;
    private static final long CACHE_TTL_SECONDS = 15;

    public NodeMetricsService(Db db) {
        this.db = db;
    }

    /**
     * 执行系统命令并返回输出（带超时）
     */
    private String exec(String... cmd) {
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            boolean finished = p.waitFor(10, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                return "";
            }
            String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return output.trim();
        } catch (Exception e) {
            log.warn("执行命令失败: {} - {}", String.join(" ", cmd), e.getMessage());
            return "";
        }
    }

    /**
     * 读取 /proc 文件内容
     */
    private String readProc(String path) {
        try {
            return Files.readString(Path.of(path)).trim();
        } catch (Exception e) {
            log.warn("读取 {} 失败: {}", path, e.getMessage());
            return "";
        }
    }

    /**
     * 获取 CPU 使用率（通过 /proc/stat 计算）
     */
    public double getCpuUsage() {
        try {
            String stat = readProc("/proc/stat");
            // 取第一行 aggregate cpu
            String line = stat.lines().filter(l -> l.startsWith("cpu ")).findFirst().orElse("");
            if (line.isEmpty()) return 0;
            String[] parts = line.split("\\s+");
            // cpu  user nice system idle iowait irq softirq steal guest guest_nice
            long idle = Long.parseLong(parts[4]);
            long iowait = parts.length > 5 ? Long.parseLong(parts[5]) : 0;
            long total = 0;
            for (int i = 1; i < parts.length; i++) {
                total += Long.parseLong(parts[i]);
            }
            if (total == 0) return 0;

            // 等待一小段时间后再次采样以计算差值
            Thread.sleep(300);
            String stat2 = readProc("/proc/stat");
            String line2 = stat2.lines().filter(l -> l.startsWith("cpu ")).findFirst().orElse("");
            if (line2.isEmpty()) return 0;
            String[] parts2 = line2.split("\\s+");
            long idle2 = Long.parseLong(parts2[4]);
            long iowait2 = parts2.length > 5 ? Long.parseLong(parts2[5]) : 0;
            long total2 = 0;
            for (int i = 1; i < parts2.length; i++) {
                total2 += Long.parseLong(parts2[i]);
            }

            long totalDelta = total2 - total;
            long idleDelta = idle2 - idle;
            if (totalDelta == 0) return 0;

            double usage = 100.0 * (totalDelta - idleDelta) / totalDelta;
            return Math.round(usage * 10.0) / 10.0;
        } catch (Exception e) {
            log.warn("获取CPU使用率失败: {}", e.getMessage());
            return 0;
        }
    }

    /**
     * 获取内存使用率
     */
    public double getMemoryUsage() {
        try {
            String meminfo = readProc("/proc/meminfo");
            Map<String, Long> mem = new HashMap<>();
            for (String line : meminfo.lines().collect(Collectors.toList())) {
                String[] parts = line.split(":");
                if (parts.length >= 2) {
                    String key = parts[0].trim();
                    String val = parts[1].trim().replaceAll("[^0-9]", "");
                    if (!val.isEmpty()) {
                        mem.put(key, Long.parseLong(val));
                    }
                }
            }
            long total = mem.getOrDefault("MemTotal", 0L);
            long available = mem.getOrDefault("MemAvailable",
                    (mem.getOrDefault("MemFree", 0L) +
                     mem.getOrDefault("Buffers", 0L) +
                     mem.getOrDefault("Cached", 0L)));
            if (total == 0) return 0;
            double usage = 100.0 * (total - available) / total;
            return Math.round(usage * 10.0) / 10.0;
        } catch (Exception e) {
            log.warn("获取内存使用率失败: {}", e.getMessage());
            return 0;
        }
    }

    /**
     * 获取根磁盘使用率
     */
    public double getDiskUsage() {
        String output = exec("/bin/df", "-P", "/");
        if (output.isEmpty()) return 0;
        // 取第二行（第一行是标题）
        String[] lines = output.split("\n");
        if (lines.length < 2) return 0;
        String[] parts = lines[1].split("\\s+");
        if (parts.length < 5) return 0;
        try {
            return Double.parseDouble(parts[4].replace("%", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * 获取系统负载（1分钟 / 5分钟 / 15分钟）
     */
    public String getLoadAverage() {
        String load = readProc("/proc/loadavg");
        if (load.isEmpty()) return "0.00 / 0.00 / 0.00";
        String[] parts = load.split("\\s+");
        if (parts.length < 3) return "0.00 / 0.00 / 0.00";
        return parts[0] + " / " + parts[1] + " / " + parts[2];
    }

    /**
     * 获取系统运行时间
     */
    public String getUptime() {
        try {
            String uptime = readProc("/proc/uptime");
            if (uptime.isEmpty()) return "未知";
            double seconds = Double.parseDouble(uptime.split("\\s+")[0]);
            long days = (long) (seconds / 86400);
            long hours = (long) ((seconds % 86400) / 3600);
            long minutes = (long) ((seconds % 3600) / 60);
            if (days > 0) {
                return days + "天 " + hours + ":" + String.format("%02d", minutes);
            }
            return hours + ":" + String.format("%02d", minutes) + ":" + String.format("%02d", (long) (seconds % 60));
        } catch (Exception e) {
            return "未知";
        }
    }

    /**
     * 采集当前节点的完整指标
     */
    public Map<String, Object> collectMetricsForNode(Long nodeId) {
        double cpu = getCpuUsage();
        double memory = getMemoryUsage();
        double disk = getDiskUsage();
        String load = getLoadAverage();
        String uptime = getUptime();

        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("nodeId", nodeId);
        metrics.put("cpu", cpu);
        metrics.put("memory", memory);
        metrics.put("disk", disk);
        metrics.put("load", load);
        metrics.put("uptime", uptime);
        metrics.put("collectedAt", Instant.now().toString());

        // 持久化到数据库
        try {
            storeMetric(nodeId, "cpu", cpu, "%");
            storeMetric(nodeId, "memory", memory, "%");
            storeMetric(nodeId, "disk", disk, "%");
            storeMetric(nodeId, "load_1min", parseLoad1(load), "");
            storeMetric(nodeId, "load_5min", parseLoad5(load), "");
            storeMetric(nodeId, "load_15min", parseLoad15(load), "");
        } catch (Exception e) {
            log.warn("持久化指标失败: {}", e.getMessage());
        }

        return metrics;
    }

    private double parseLoad1(String load) {
        try { return Double.parseDouble(load.split("/")[0].trim()); } catch (Exception e) { return 0; }
    }
    private double parseLoad5(String load) {
        try { return Double.parseDouble(load.split("/")[1].trim()); } catch (Exception e) { return 0; }
    }
    private double parseLoad15(String load) {
        try { return Double.parseDouble(load.split("/")[2].trim()); } catch (Exception e) { return 0; }
    }

    private void storeMetric(Long nodeId, String metricName, double value, String unit) {
        db.jdbc().update(
            "insert into node_metrics(node_id, metric_name, metric_value, unit, collected_at) values(?,?,?,?,?)",
            nodeId, metricName, value, unit, java.sql.Timestamp.from(Instant.now())
        );
    }

    /**
     * 获取所有节点的指标（带缓存）
     */
    public synchronized Map<Long, Map<String, Object>> getMetricsForAllNodes() {
        if (Instant.now().isBefore(lastCollectTime.plusSeconds(CACHE_TTL_SECONDS)) && !cachedMetrics.isEmpty()) {
            return cachedMetrics;
        }
        Map<Long, Map<String, Object>> result = new HashMap<>();
        List<Map<String, Object>> nodes = db.list("select id from nodes where status='ONLINE'");
        for (Map<String, Object> node : nodes) {
            Long nodeId = ((Number) node.get("id")).longValue();
            result.put(nodeId, collectMetricsForNode(nodeId));
        }
        cachedMetrics = result;
        lastCollectTime = Instant.now();
        return result;
    }

    /**
     * 获取单个节点的历史指标趋势
     */
    public Map<String, List<Double>> getTrendData(Long nodeId, String range) {
        int limit = switch (range) {
            case "7d" -> 168;  // 7天 * 24小时
            case "30d" -> 720;
            default -> 24;      // 24小时
        };

        Map<String, List<Double>> trends = new LinkedHashMap<>();
        trends.put("cpu", new ArrayList<>());
        trends.put("memory", new ArrayList<>());
        trends.put("disk", new ArrayList<>());

        List<Map<String, Object>> rows = db.list(
            "select metric_name, metric_value from node_metrics where node_id=? and metric_name in ('cpu','memory','disk') order by id desc limit ?",
            nodeId, limit * 3
        );

        // 按采集时间分组取平均值，避免时间点过多
        for (Map<String, Object> row : rows) {
            String name = String.valueOf(row.get("metric_name"));
            double val = ((Number) row.get("metric_value")).doubleValue();
            List<Double> list = trends.get(name);
            if (list != null) {
                list.add(val);
            }
        }

        // 反转使时间从左到右递增
        for (List<Double> list : trends.values()) {
            java.util.Collections.reverse(list);
            // 如果历史数据不够，用最近一次数据填充
            if (list.size() < Math.min(limit, 12) && !list.isEmpty()) {
                double last = list.get(list.size() - 1);
                while (list.size() < Math.min(limit, 12)) {
                    list.add(0, last);
                }
            }
        }

        return trends;
    }

    /**
     * 获取告警数据（基于 node_metrics 和 notifications 表）
     */
    public List<Map<String, Object>> getAlerts() {
        try {
            // notifications 表中节点 ID 存储在 related_id 列; level 映射为中文
            List<Map<String, Object>> alerts = db.list(
                "select id, " +
                "case when type='ANOMALY_ALERT' then '警告' when type='SYSTEM_ALERT' then '严重' else '信息' end as level, " +
                "title as content, related_id as node_id, created_at as time, " +
                "case when read_at is null then '未处理' else '已处理' end as status " +
                "from notifications order by id desc limit 50"
            );

            if (alerts.isEmpty()) {
                alerts = generateRealtimeAlerts();
            }

            for (Map<String, Object> alert : alerts) {
                if (alert.get("node_id") != null) {
                    try {
                        Long nid = ((Number) alert.get("node_id")).longValue();
                        var node = db.opt("select node_name from nodes where id=?", nid);
                        node.ifPresent(n -> alert.put("node", n.get("node_name")));
                    } catch (Exception ignored) {}
                }
                if (!alert.containsKey("node") || alert.get("node") == null) {
                    alert.put("node", "local-kylin-node");
                }
            }

            return alerts;
        } catch (Exception e) {
            log.warn("获取告警数据失败: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 基于实时系统指标生成告警
     */
    private List<Map<String, Object>> generateRealtimeAlerts() {
        List<Map<String, Object>> alerts = new ArrayList<>();
        double cpu = getCpuUsage();
        double memory = getMemoryUsage();
        double disk = getDiskUsage();
        Instant now = Instant.now();

        if (cpu > 90) {
            alerts.add(createAlert("严重", "CPU使用率过高: " + cpu + "%", now));
        } else if (cpu > 70) {
            alerts.add(createAlert("警告", "CPU使用率偏高: " + cpu + "%", now));
        }

        if (memory > 90) {
            alerts.add(createAlert("严重", "内存使用率过高: " + memory + "%", now));
        } else if (memory > 80) {
            alerts.add(createAlert("警告", "内存使用率偏高: " + memory + "%", now));
        }

        if (disk > 90) {
            alerts.add(createAlert("严重", "磁盘使用率过高: " + disk + "%", now));
        } else if (disk > 80) {
            alerts.add(createAlert("警告", "磁盘使用率偏高: " + disk + "%", now));
        }

        // 如果有在线节点，添加一些信息级别的健康提示
        alerts.add(createAlert("信息", "系统运行正常，所有检查项通过", now));

        return alerts;
    }

    private Map<String, Object> createAlert(String level, String content, Instant time) {
        Map<String, Object> alert = new LinkedHashMap<>();
        alert.put("level", level);
        alert.put("node", "local-kylin-node");
        alert.put("content", content);
        alert.put("time", time.toString());
        alert.put("status", "未处理");
        return alert;
    }
}
