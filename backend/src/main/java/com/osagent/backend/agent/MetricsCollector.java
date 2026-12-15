package com.osagent.backend.agent;

import oshi.SystemInfo;
import oshi.hardware.*;
import oshi.software.os.FileSystem;
import oshi.software.os.OSFileStore;
import oshi.software.os.OperatingSystem;
import org.springframework.stereotype.Service;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jakarta.annotation.PostConstruct;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/**
 * 真实系统指标采集服务。
 * 主方案：OSHI（跨平台，功能完整）
 * 备选方案：纯 Java /proc 文件系统读取（无 native 依赖，龙芯/低 GLIBC 环境自动切换）
 */
@Slf4j
@Service
public class MetricsCollector {

    private static final Logger log = LoggerFactory.getLogger(MetricsCollector.class);

    // ──────────── OSHI 实例 ────────────
    private SystemInfo systemInfo;
    private HardwareAbstractionLayer hardware;
    private OperatingSystem os;
    private volatile boolean available = false;

    // ──────────── 网络速率计算缓存 ────────────
    private long prevRxBytes = 0;
    private long prevTxBytes = 0;
    private long prevNetworkTime = System.currentTimeMillis();

    // ──────────── /proc CPU 差值缓存（纯 Java 方案用） ────────────
    private long prevCpuIdle = 0;
    private long prevCpuTotal = 0;

    @PostConstruct
    void init() {
        try {
            systemInfo = new SystemInfo();
            hardware = systemInfo.getHardware();
            os = systemInfo.getOperatingSystem();
            available = true;
            log.info("OSHI 系统指标采集已就绪: {} / {} logical CPUs",
                    os.getVersionInfo(), hardware.getProcessor().getLogicalProcessorCount());
        } catch (Throwable e) {
            log.warn("OSHI 初始化失败，切换为纯 Java /proc 模式: {}", e.getMessage());
            available = false;
        }
    }

    // ════════════════════ 对外接口 ════════════════════

    /** 采集当前节点的所有指标 */
    public Map<String, Object> collectAllMetrics(String nodeId) {
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("nodeId", nodeId);
        metrics.put("timestamp", System.currentTimeMillis());
        metrics.put("cpu", collectCpuMetrics());
        metrics.put("memory", collectMemoryMetrics());
        metrics.put("disk", collectDiskMetrics());
        metrics.put("network", collectNetworkMetrics());
        metrics.put("process", collectProcessMetrics());
        metrics.put("load", collectLoadMetrics());
        return metrics;
    }

    // ════════════════════ CPU ════════════════════

    public Map<String, Object> collectCpuMetrics() {
        Map<String, Object> cpu = new LinkedHashMap<>();
        if (available) return collectCpuOshi(cpu);
        return collectCpuProc(cpu);
    }

    private Map<String, Object> collectCpuOshi(Map<String, Object> cpu) {
        try {
            CentralProcessor processor = hardware.getProcessor();
            double usage = processor.getSystemLoadAverage(1)[0];
            if (usage < 0) {
                long[] prevTicks = processor.getSystemCpuLoadTicks();
                Thread.sleep(500);
                usage = processor.getSystemCpuLoadBetweenTicks(prevTicks) * 100;
            } else {
                int logicalProcessors = processor.getLogicalProcessorCount();
                usage = (usage / logicalProcessors) * 100;
            }
            cpu.put("usage", Math.max(0, Math.min(100, usage)));
            cpu.put("cores", processor.getPhysicalProcessorCount());
            cpu.put("logicalProcessors", processor.getLogicalProcessorCount());
            cpu.put("model", processor.getProcessorIdentifier().getName());
            long[][] oldTicks = processor.getProcessorCpuLoadTicks();
            double[] perCore = processor.getProcessorCpuLoadBetweenTicks(oldTicks);
            List<Double> coreUsages = new ArrayList<>();
            for (double d : perCore) coreUsages.add(Math.round(d * 10000.0) / 100.0);
            cpu.put("perCoreUsage", coreUsages);
            Sensors sensors = hardware.getSensors();
            try { cpu.put("temperature", sensors.getCpuTemperature()); } catch (Exception ignored) {}
        } catch (Exception e) {
            log.warn("CPU 指标采集失败: {}", e.getMessage());
            cpu.put("usage", 0.0); cpu.put("error", e.getMessage());
        }
        return cpu;
    }

    private Map<String, Object> collectCpuProc(Map<String, Object> cpu) {
        try {
            List<String> lines = readProcFile("/proc/stat");
            if (lines.isEmpty()) { cpu.put("usage", 0.0); return cpu; }

            String[] parts = lines.get(0).replaceFirst("cpu\\s+", "").trim().split("\\s+");
            long user = parseLong(parts, 0), nice = parseLong(parts, 1), system = parseLong(parts, 2);
            long idle = parseLong(parts, 3), iowait = parseLong(parts, 4), irq = parseLong(parts, 5);
            long softirq = parseLong(parts, 6), steal = parseLong(parts, 7);
            long total = user + nice + system + idle + iowait + irq + softirq + steal;

            double usage = 0;
            if (prevCpuTotal > 0) {
                long totalDiff = total - prevCpuTotal;
                long idleDiff = idle - prevCpuIdle;
                usage = totalDiff > 0 ? (totalDiff - idleDiff) * 100.0 / totalDiff : 0;
            }
            prevCpuIdle = idle;
            prevCpuTotal = total;

            cpu.put("usage", Math.round(usage * 100.0) / 100.0);
            cpu.put("cores", Runtime.getRuntime().availableProcessors());
            cpu.put("logicalProcessors", Runtime.getRuntime().availableProcessors());

            // 从 /proc/cpuinfo 取 model name
            List<String> cpuinfo = readProcFile("/proc/cpuinfo");
            for (String l : cpuinfo) {
                if (l.startsWith("model name") || l.startsWith("Model Name") || l.startsWith("cpu model")) {
                    cpu.put("model", l.split(":")[1].trim());
                    break;
                }
            }
        } catch (Exception e) {
            log.warn("CPU /proc 采集失败: {}", e.getMessage());
            cpu.put("usage", 0.0); cpu.put("cores", 0);
        }
        return cpu;
    }

    // ════════════════════ 内存 ════════════════════

    public Map<String, Object> collectMemoryMetrics() {
        Map<String, Object> memory = new LinkedHashMap<>();
        if (available) return collectMemoryOshi(memory);
        return collectMemoryProc(memory);
    }

    private Map<String, Object> collectMemoryOshi(Map<String, Object> m) {
        try {
            GlobalMemory mem = hardware.getMemory();
            long total = mem.getTotal(), available = mem.getAvailable(), used = total - available;
            m.put("total", total);
            m.put("totalGB", gb(total));
            m.put("used", used);
            m.put("usedGB", gb(used));
            m.put("available", available);
            m.put("availableGB", gb(available));
            m.put("usage", pct(used, total));
            VirtualMemory vm = mem.getVirtualMemory();
            m.put("swapTotal", vm.getSwapTotal());
            m.put("swapUsed", vm.getSwapUsed());
            m.put("swapUsage", vm.getSwapTotal() > 0 ? pct(vm.getSwapUsed(), vm.getSwapTotal()) : 0);
        } catch (Exception e) {
            log.warn("内存指标采集失败: {}", e.getMessage());
            m.put("usage", 0.0); m.put("error", e.getMessage());
        }
        return m;
    }

    private Map<String, Object> collectMemoryProc(Map<String, Object> m) {
        try {
            Map<String, Long> mem = parseKeyValueFile("/proc/meminfo");
            long total = mem.getOrDefault("MemTotal", 0L) * 1024;
            long available = mem.getOrDefault("MemAvailable", 0L) * 1024;
            if (available == 0) {
                // 内核 < 3.14 没有 MemAvailable，用 MemFree + Buffers + Cached 估算
                available = (mem.getOrDefault("MemFree", 0L) + mem.getOrDefault("Buffers", 0L) + mem.getOrDefault("Cached", 0L)) * 1024;
            }
            long used = total - available;
            m.put("total", total);
            m.put("totalGB", gb(total));
            m.put("used", used);
            m.put("usedGB", gb(used));
            m.put("available", available);
            m.put("availableGB", gb(available));
            m.put("usage", pct(used, total));
            long swapTotal = mem.getOrDefault("SwapTotal", 0L) * 1024;
            long swapFree = mem.getOrDefault("SwapFree", 0L) * 1024;
            long swapUsed = swapTotal - swapFree;
            m.put("swapTotal", swapTotal);
            m.put("swapUsed", swapUsed);
            m.put("swapUsage", swapTotal > 0 ? pct(swapUsed, swapTotal) : 0);
        } catch (Exception e) {
            log.warn("内存 /proc 采集失败: {}", e.getMessage());
            m.put("usage", 0.0);
        }
        return m;
    }

    // ════════════════════ 磁盘 ════════════════════

    public Map<String, Object> collectDiskMetrics() {
        Map<String, Object> disk = new LinkedHashMap<>();
        if (available) return collectDiskOshi(disk);
        return collectDiskJdk(disk);
    }

    private Map<String, Object> collectDiskOshi(Map<String, Object> disk) {
        try {
            FileSystem fs = os.getFileSystem();
            List<OSFileStore> stores = fs.getFileStores();
            long totalSpace = 0, usedSpace = 0;
            List<Map<String, Object>> partitions = new ArrayList<>();
            for (OSFileStore store : stores) {
                long total = store.getTotalSpace(), free = store.getUsableSpace(), used = total - free;
                if (total > 0) {
                    totalSpace += total; usedSpace += used;
                    Map<String, Object> p = new LinkedHashMap<>();
                    p.put("name", store.getName()); p.put("mount", store.getMount());
                    p.put("total", total); p.put("totalGB", gb(total));
                    p.put("used", used); p.put("usedGB", gb(used));
                    p.put("usage", pct(used, total)); p.put("type", store.getType());
                    partitions.add(p);
                }
            }
            disk.put("total", totalSpace); disk.put("totalGB", gb(totalSpace));
            disk.put("used", usedSpace); disk.put("usedGB", gb(usedSpace));
            disk.put("usage", totalSpace > 0 ? pct(usedSpace, totalSpace) : 0);
            disk.put("partitions", partitions);
            List<HWDiskStore> diskStores = hardware.getDiskStores();
            long rb = 0, wb = 0;
            for (HWDiskStore ds : diskStores) { rb += ds.getReadBytes(); wb += ds.getWriteBytes(); }
            disk.put("readBytes", rb); disk.put("writeBytes", wb);
        } catch (Exception e) {
            log.warn("磁盘指标采集失败: {}", e.getMessage());
            disk.put("usage", 0.0); disk.put("error", e.getMessage());
        }
        return disk;
    }

    private Map<String, Object> collectDiskJdk(Map<String, Object> disk) {
        try {
            long totalSpace = 0, usedSpace = 0;
            List<Map<String, Object>> partitions = new ArrayList<>();
            for (File root : File.listRoots()) {
                long total = root.getTotalSpace(), free = root.getUsableSpace(), used = total - free;
                if (total > 0) {
                    totalSpace += total; usedSpace += used;
                    Map<String, Object> p = new LinkedHashMap<>();
                    p.put("name", root.getPath()); p.put("mount", root.getPath());
                    p.put("total", total); p.put("totalGB", gb(total));
                    p.put("used", used); p.put("usedGB", gb(used));
                    p.put("usage", pct(used, total)); p.put("type", "");
                    partitions.add(p);
                }
            }
            disk.put("total", totalSpace); disk.put("totalGB", gb(totalSpace));
            disk.put("used", usedSpace); disk.put("usedGB", gb(usedSpace));
            disk.put("usage", totalSpace > 0 ? pct(usedSpace, totalSpace) : 0);
            disk.put("partitions", partitions);
            disk.put("readBytes", 0L); disk.put("writeBytes", 0L);
        } catch (Exception e) {
            log.warn("磁盘 JDK 采集失败: {}", e.getMessage());
            disk.put("usage", 0.0);
        }
        return disk;
    }

    // ════════════════════ 网络 ════════════════════

    public Map<String, Object> collectNetworkMetrics() {
        Map<String, Object> network = new LinkedHashMap<>();
        if (available) return collectNetworkOshi(network);
        return collectNetworkProc(network);
    }

    private Map<String, Object> collectNetworkOshi(Map<String, Object> net) {
        try {
            List<NetworkIF> interfaces = hardware.getNetworkIFs();
            long totalRx = 0, totalTx = 0, totalRxPkt = 0, totalTxPkt = 0, totalRxErr = 0, totalTxErr = 0;
            List<Map<String, Object>> ifaces = new ArrayList<>();
            for (NetworkIF nif : interfaces) {
                nif.updateAttributes();
                long rx = nif.getBytesRecv(), tx = nif.getBytesSent();
                totalRx += rx; totalTx += tx;
                totalRxPkt += nif.getPacketsRecv(); totalTxPkt += nif.getPacketsSent();
                totalRxErr += nif.getInErrors(); totalTxErr += nif.getOutErrors();
                Map<String, Object> iface = new LinkedHashMap<>();
                iface.put("name", nif.getName()); iface.put("displayName", nif.getDisplayName());
                iface.put("rxBytes", rx); iface.put("txBytes", tx);
                iface.put("rxPackets", nif.getPacketsRecv()); iface.put("txPackets", nif.getPacketsSent());
                iface.put("speed", nif.getSpeed()); iface.put("ipv4", nif.getIPv4addr()); iface.put("mac", nif.getMacaddr());
                ifaces.add(iface);
            }
            net.put("interfaces", ifaces);
            net.put("totalRxBytes", totalRx); net.put("totalTxBytes", totalTx);
            net.put("totalRxPackets", totalRxPkt); net.put("totalTxPackets", totalTxPkt);
            net.put("totalRxErrors", totalRxErr); net.put("totalTxErrors", totalTxErr);
            long now = System.currentTimeMillis(), diff = now - prevNetworkTime;
            if (diff > 0 && prevRxBytes > 0) {
                net.put("rxRateKBps", (totalRx - prevRxBytes) * 1000 / diff / 1024);
                net.put("txRateKBps", (totalTx - prevTxBytes) * 1000 / diff / 1024);
            }
            prevRxBytes = totalRx; prevTxBytes = totalTx; prevNetworkTime = now;
        } catch (Exception e) {
            log.warn("网络指标采集失败: {}", e.getMessage());
            net.put("error", e.getMessage());
        }
        return net;
    }

    private Map<String, Object> collectNetworkProc(Map<String, Object> net) {
        try {
            List<String> lines = readProcFile("/proc/net/dev");
            long totalRx = 0, totalTx = 0;
            List<Map<String, Object>> ifaces = new ArrayList<>();
            for (int i = 2; i < lines.size(); i++) { // skip header
                String line = lines.get(i).trim();
                if (line.isEmpty()) continue;
                String[] parts = line.split("\\s+");
                String name = parts[0].replace(":", "");
                if ("lo".equals(name)) continue; // skip loopback
                long rx = Long.parseLong(parts[1]), tx = Long.parseLong(parts[9]);
                totalRx += rx; totalTx += tx;
                Map<String, Object> iface = new LinkedHashMap<>();
                iface.put("name", name); iface.put("displayName", name);
                iface.put("rxBytes", rx); iface.put("txBytes", tx);
                iface.put("rxPackets", Long.parseLong(parts[2])); iface.put("txPackets", Long.parseLong(parts[10]));
                ifaces.add(iface);
            }
            net.put("interfaces", ifaces);
            net.put("totalRxBytes", totalRx); net.put("totalTxBytes", totalTx);
            long now = System.currentTimeMillis(), diff = now - prevNetworkTime;
            if (diff > 0 && prevRxBytes > 0) {
                net.put("rxRateKBps", (totalRx - prevRxBytes) * 1000 / diff / 1024);
                net.put("txRateKBps", (totalTx - prevTxBytes) * 1000 / diff / 1024);
            }
            prevRxBytes = totalRx; prevTxBytes = totalTx; prevNetworkTime = now;
        } catch (Exception e) {
            log.warn("网络 /proc 采集失败: {}", e.getMessage());
        }
        return net;
    }

    // ════════════════════ 进程 ════════════════════

    public Map<String, Object> collectProcessMetrics() {
        Map<String, Object> process = new LinkedHashMap<>();
        if (available) return collectProcessOshi(process);
        return collectProcessJdk(process);
    }

    private Map<String, Object> collectProcessOshi(Map<String, Object> p) {
        try {
            p.put("count", os.getProcessCount());
            p.put("threadCount", os.getThreadCount());
            List<oshi.software.os.OSProcess> procs = os.getProcesses(null, null, 10);
            List<Map<String, Object>> top = new ArrayList<>();
            for (oshi.software.os.OSProcess proc : procs) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("pid", proc.getProcessID()); m.put("name", proc.getName());
                m.put("cpu", Math.round(proc.getProcessCpuLoadCumulative() * 10000) / 100.0);
                m.put("memory", proc.getResidentSetSize());
                m.put("memoryMB", Math.round(proc.getResidentSetSize() / 1024.0 / 1024.0 * 100) / 100.0);
                m.put("state", proc.getState().name());
                top.add(m);
            }
            p.put("topByCpu", top);
        } catch (Exception e) {
            log.warn("进程指标采集失败: {}", e.getMessage());
            p.put("error", e.getMessage());
        }
        return p;
    }

    private Map<String, Object> collectProcessJdk(Map<String, Object> p) {
        try {
            p.put("count", ProcessHandle.allProcesses().count());
            p.put("threadCount", Thread.activeCount()); // 仅 JVM 线程，/proc 获取全局线程数较复杂
            p.put("topByCpu", List.of());
        } catch (Exception e) {
            log.warn("进程 JDK 采集失败: {}", e.getMessage());
            p.put("count", 0);
        }
        return p;
    }

    // ════════════════════ 负载 ════════════════════

    public Map<String, Object> collectLoadMetrics() {
        Map<String, Object> load = new LinkedHashMap<>();
        if (available) return collectLoadOshi(load);
        return collectLoadProc(load);
    }

    private Map<String, Object> collectLoadOshi(Map<String, Object> load) {
        try {
            double[] la = hardware.getProcessor().getSystemLoadAverage(3);
            load.put("load1", la[0] >= 0 ? round2(la[0]) : 0);
            load.put("load5", la[1] >= 0 ? round2(la[1]) : 0);
            load.put("load15", la[2] >= 0 ? round2(la[2]) : 0);
            load.put("uptimeSeconds", os.getSystemUptime());
            load.put("os", os.toString());
            load.put("osFamily", os.getFamily());
            load.put("osVersion", os.getVersionInfo().toString());
        } catch (Exception e) {
            log.warn("负载指标采集失败: {}", e.getMessage());
            load.put("error", e.getMessage());
        }
        return load;
    }

    private Map<String, Object> collectLoadProc(Map<String, Object> load) {
        try {
            List<String> la = readProcFile("/proc/loadavg");
            if (!la.isEmpty()) {
                String[] parts = la.get(0).split("\\s+");
                load.put("load1", parseDouble(parts, 0));
                load.put("load5", parseDouble(parts, 1));
                load.put("load15", parseDouble(parts, 2));
            }
            // uptime
            List<String> uptimeLines = readProcFile("/proc/uptime");
            if (!uptimeLines.isEmpty()) {
                load.put("uptimeSeconds", (long) parseDouble(uptimeLines.get(0).split("\\s+"), 0));
            }
            // OS info from /proc/version
            List<String> ver = readProcFile("/proc/version");
            String osStr = ver.isEmpty() ? "Linux" : ver.get(0).split("\\(")[0].trim();
            load.put("os", osStr);
            load.put("osFamily", "Linux");
            load.put("osVersion", osStr);
        } catch (Exception e) {
            log.warn("负载 /proc 采集失败: {}", e.getMessage());
            load.put("load1", 0.0);
        }
        return load;
    }

    // ════════════════════ 系统信息 ════════════════════

    public Map<String, Object> getSystemInfo() {
        Map<String, Object> info = new LinkedHashMap<>();
        if (available) return getSystemInfoOshi(info);
        return getSystemInfoProc(info);
    }

    private Map<String, Object> getSystemInfoOshi(Map<String, Object> info) {
        info.put("os", os.toString());
        info.put("cpuModel", hardware.getProcessor().getProcessorIdentifier().getName());
        info.put("cpuCores", hardware.getProcessor().getPhysicalProcessorCount());
        info.put("cpuLogical", hardware.getProcessor().getLogicalProcessorCount());
        info.put("memoryGB", gb(hardware.getMemory().getTotal()));
        info.put("hostname", os.getNetworkParams().getHostName());
        return info;
    }

    private Map<String, Object> getSystemInfoProc(Map<String, Object> info) {
        try {
            List<String> ver = readProcFile("/proc/version");
            info.put("os", ver.isEmpty() ? "Linux" : ver.get(0).trim());
            // CPU model
            List<String> cpuinfo = readProcFile("/proc/cpuinfo");
            for (String l : cpuinfo) {
                if (l.startsWith("model name") || l.startsWith("cpu model")) {
                    info.put("cpuModel", l.split(":")[1].trim());
                    break;
                }
            }
            int cores = Runtime.getRuntime().availableProcessors();
            info.put("cpuCores", cores);
            info.put("cpuLogical", cores);
            // memory total from /proc/meminfo
            Map<String, Long> mem = parseKeyValueFile("/proc/meminfo");
            info.put("memoryGB", gb(mem.getOrDefault("MemTotal", 0L) * 1024));
            // hostname
            try {
                info.put("hostname", Files.readString(Path.of("/etc/hostname")).trim());
            } catch (Exception e) {
                info.put("hostname", "unknown");
            }
        } catch (Exception e) {
            log.warn("系统信息 /proc 采集失败: {}", e.getMessage());
            info.put("os", "N/A");
        }
        return info;
    }

    // ════════════════════ 工具方法 ════════════════════

    private static List<String> readProcFile(String path) {
        try {
            return Files.readAllLines(Path.of(path));
        } catch (Exception e) {
            return List.of();
        }
    }

    /** 解析 key:value 格式的 /proc 文件（单位：kB） */
    private static Map<String, Long> parseKeyValueFile(String path) {
        Map<String, Long> map = new LinkedHashMap<>();
        for (String line : readProcFile(path)) {
            int idx = line.indexOf(':');
            if (idx < 0) continue;
            String key = line.substring(0, idx).trim();
            String val = line.substring(idx + 1).trim().replaceAll("\\s*kB$", "").trim();
            try { map.put(key, Long.parseLong(val)); } catch (NumberFormatException ignored) {}
        }
        return map;
    }

    private static double pct(long part, long total) {
        return total > 0 ? Math.round((double) part / total * 10000) / 100.0 : 0;
    }

    private static double gb(long bytes) {
        return Math.round(bytes / 1024.0 / 1024.0 / 1024.0 * 100) / 100.0;
    }

    private static double round2(double v) { return Math.round(v * 100) / 100.0; }

    private static long parseLong(String[] arr, int idx) {
        return idx < arr.length ? Long.parseLong(arr[idx]) : 0;
    }

    private static double parseDouble(String[] arr, int idx) {
        return idx < arr.length ? Double.parseDouble(arr[idx]) : 0;
    }
}
