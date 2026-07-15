package com.osagent.backend.controller;

import com.osagent.backend.common.ApiResponse;
import com.osagent.backend.db.Db;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/v2/audit")
public class AuditStatsController {

    private final Db db;
    public AuditStatsController(Db db) { this.db = db; }

    /**
     * 获取审计统计数据
     */
    @GetMapping("/stats")
    public ApiResponse<Map<String, Object>> getAuditStats() {
        Map<String, Object> result = new HashMap<>();
        
        Map<String, Object> today = db.one("SELECT COUNT(*) as cnt FROM audit_logs WHERE DATE(created_at) = CURDATE()");
        int todayCount = ((Number) today.get("cnt")).intValue();
        
        Map<String, Object> yesterday = db.one("SELECT COUNT(*) as cnt FROM audit_logs WHERE DATE(created_at) = DATE_SUB(CURDATE(), INTERVAL 1 DAY)");
        int yesterdayCount = ((Number) yesterday.get("cnt")).intValue();
        
        int total = ((Number) db.one("SELECT COUNT(*) as cnt FROM audit_logs").get("cnt")).intValue();
        
        String todayTrend = yesterdayCount > 0 ? 
            String.format("%+.1f%%", ((todayCount - yesterdayCount) * 100.0 / yesterdayCount)) : "+0%";
        
        result.put("today", todayCount);
        result.put("todayTrend", todayTrend);
        result.put("avgResponseTime", 1.0);
        result.put("responseTrend", "-0%");
        
        List<String> dates = new ArrayList<>();
        List<Integer> toolCalls = new ArrayList<>();
        List<Integer> approvals = new ArrayList<>();
        List<Integer> blocks = new ArrayList<>();
        
        for (int i = 6; i >= 0; i--) {
            Calendar cal = Calendar.getInstance();
            cal.add(Calendar.DAY_OF_MONTH, -i);
            String dateStr = String.format("%d/%d", cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH));
            String sqlDate = String.format("%tF", cal); // yyyy-MM-dd
            dates.add(dateStr);

            // 查询当日各分类数量
            Map<String, Object> dayStats = db.one(
                "SELECT " +
                " COALESCE(SUM(CASE WHEN action IN ('agent.message.send','session.create','session.delete','run.create','run.retry') THEN 1 ELSE 0 END),0) AS t," +
                " COALESCE(SUM(CASE WHEN action LIKE '%approval%' THEN 1 ELSE 0 END),0) AS a," +
                " COALESCE(SUM(CASE WHEN action IN ('run.cancel','tool.block','policy.reject') OR action LIKE '%block%' OR action LIKE '%reject%' THEN 1 ELSE 0 END),0) AS b " +
                "FROM audit_logs WHERE DATE(created_at) = ?", sqlDate);
            toolCalls.add(((Number)dayStats.get("t")).intValue());
            approvals.add(((Number)dayStats.get("a")).intValue());
            blocks.add(((Number)dayStats.get("b")).intValue());
        }
        
        Map<String, Object> trendData = new HashMap<>();
        trendData.put("dates", dates);
        trendData.put("toolCalls", toolCalls);
        trendData.put("approvals", approvals);
        trendData.put("blocks", blocks);
        result.put("trendData", trendData);
        
        Map<String, Object> storage = new HashMap<>();
        storage.put("retentionDays", 180);
        storage.put("autoArchive", true);
        // 从 backups 表获取最近归档时间
        try {
            Map<String, Object> lastBackup = db.opt("SELECT completed_at FROM system_backups WHERE status='SUCCESS' ORDER BY completed_at DESC LIMIT 1").orElse(null);
            storage.put("lastArchive", lastBackup != null ? lastBackup.get("completed_at") : null);
        } catch (Exception e) {
            storage.put("lastArchive", null);
        }
        // 基于实际日志条数计算使用率（假设容量上限为10万条）
        int count = ((Number) db.one("SELECT COUNT(*) as cnt FROM audit_logs").get("cnt")).intValue();
        int usagePercent = Math.min(100, count * 100 / 100000);
        storage.put("usagePercent", usagePercent);
        result.put("storage", storage);
        
        return ApiResponse.ok(result);
    }
}
