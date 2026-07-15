package com.osagent.backend.service;

import org.springframework.stereotype.Service;

import java.util.*;

@Service
public class MetricsService {

    /**
     * 获取指标趋势数据
     * @param range 时间范围：24h, 7d, 30d
     * @return 趋势数据
     */
    public Map<String, Object> getTrendData(String range) {
        Map<String, Object> result = new HashMap<>();
        
        // 根据时间范围确定数据点数
        int points;
        String[] labels;
        
        switch (range) {
            case "7d":
                points = 7;
                labels = new String[]{"1天前", "2天前", "3天前", "4天前", "5天前", "6天前", "今天"};
                break;
            case "30d":
                points = 12;
                labels = new String[]{"30天前", "25天前", "20天前", "15天前", "10天前", "5天前", "今天"};
                break;
            default: // 24h
                points = 12;
                labels = new String[]{"24h前", "20h前", "16h前", "12h前", "8h前", "4h前", "现在"};
        }
        
        // 生成更真实的模拟数据（模拟波动）
        result.put("cpu", generateRealisticData(points, 20, 30, 5));
        result.put("mem", generateRealisticData(points, 45, 55, 8));
        result.put("disk", generateRealisticData(points, 70, 85, 3));
        result.put("labels", labels);
        result.put("source", "simulated");
        
        return result;
    }
    
    private List<Integer> generateRealisticData(int points, int baseMin, int baseMax, int variance) {
        Random random = new Random();
        List<Integer> data = new ArrayList<>();
        int base = baseMin + random.nextInt(baseMax - baseMin);
        int current = base;
        
        for (int i = 0; i < points; i++) {
            // 模拟平滑波动，相邻数据点差异较小
            int delta = random.nextInt(variance * 2) - variance;
            current = Math.max(baseMin - 5, Math.min(baseMax + 5, current + delta));
            data.add(current);
        }
        
        // 确保最后一个数据点接近当前值
        data.set(data.size() - 1, base);
        
        return data;
    }
}
