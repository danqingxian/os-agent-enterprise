package com.osagent.backend.agent;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 跨会话记忆服务
 * 实现真正的跨会话记忆存储与检索
 */
@Slf4j
@Service
public class CrossSessionMemoryService {

    private static final Logger log = LoggerFactory.getLogger(CrossSessionMemoryService.class);

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private KnowledgeAccumulationService knowledgeService;

    /** 用户偏好缓存 */
    private final ConcurrentHashMap<String, UserPreferences> userPreferences = new ConcurrentHashMap<>();

    /**
     * 保存会话记忆
     */
    public void saveSessionMemory(String sessionId, String userId, String nodeId,
            String problem, String solution, List<String> tools, boolean success) {
        try {
            // 保存会话上下文
            jdbc.update(
                "INSERT INTO session_memories (session_id, user_id, node_id, problem, solution, tools_used, success, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, NOW())",
                sessionId, userId, nodeId, problem, solution, toJsonArray(tools), success);
            
            // 更新用户偏好
            updateUserPreferences(userId, problem, tools, success);
            
            // 如果成功，提取知识
            if (success) {
                knowledgeService.extractKnowledgeFromSolution(sessionId, nodeId, problem, solution, tools, true);
            }
            
            log.debug("保存会话记忆: sessionId={}, success={}", sessionId, success);
            
        } catch (Exception e) {
            log.warn("保存会话记忆失败: {}", e.getMessage());
        }
    }

    /**
     * 检索相关历史记忆
     */
    public List<Map<String, Object>> retrieveRelevantMemories(String problem, String nodeId, int limit) {
        try {
            // 提取关键词
            List<String> keywords = extractKeywords(problem);
            
            if (keywords.isEmpty()) {
                return Collections.emptyList();
            }
            
            // 构建查询
            StringBuilder whereClause = new StringBuilder();
            List<Object> params = new ArrayList<>();
            
            for (int i = 0; i < keywords.size(); i++) {
                if (i > 0) whereClause.append(" OR ");
                whereClause.append("problem LIKE ?");
                params.add("%" + keywords.get(i) + "%");
            }
            
            if (nodeId != null) {
                whereClause.append(" AND (node_id = ? OR node_id IS NULL)");
                params.add(nodeId);
            }
            
            params.add(limit);
            
            String sql = "SELECT session_id, problem, solution, tools_used, success, created_at " +
                        "FROM session_memories WHERE success = TRUE AND (" + whereClause + ") " +
                        "ORDER BY created_at DESC LIMIT ?";
            
            return jdbc.queryForList(sql, params.toArray());
            
        } catch (Exception e) {
            log.warn("检索历史记忆失败: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * 获取用户偏好
     */
    public UserPreferences getUserPreferences(String userId) {
        return userPreferences.computeIfAbsent(userId, this::loadUserPreferences);
    }

    /**
     * 获取节点历史问题
     */
    public List<Map<String, Object>> getNodeHistory(String nodeId, int limit) {
        try {
            return jdbc.queryForList(
                "SELECT problem, solution, tools_used, success, created_at FROM session_memories WHERE node_id = ? ORDER BY created_at DESC LIMIT ?",
                nodeId, limit);
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    /**
     * 获取常见问题模式
     */
    public List<Map<String, Object>> getCommonPatterns(int limit) {
        try {
            return jdbc.queryForList(
                "SELECT problem, COUNT(*) as count, AVG(CASE WHEN success THEN 1 ELSE 0 END) as success_rate " +
                "FROM session_memories GROUP BY problem ORDER BY count DESC LIMIT ?", limit);
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    /**
     * 获取推荐解决方案
     */
    public Optional<String> getRecommendedSolution(String problem) {
        try {
            // 先从知识库检索
            List<Map<String, Object>> knowledge = knowledgeService.matchKnowledge(problem);
            if (!knowledge.isEmpty()) {
                return Optional.of((String) knowledge.get(0).get("solution"));
            }
            
            // 再从历史记忆检索
            List<Map<String, Object>> memories = retrieveRelevantMemories(problem, null, 1);
            if (!memories.isEmpty()) {
                return Optional.of((String) memories.get(0).get("solution"));
            }
            
            return Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /**
     * 获取会话统计
     */
    public Map<String, Object> getSessionStats(String userId) {
        try {
            Map<String, Object> stats = new LinkedHashMap<>();
            
            // 总会话数
            Integer total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM session_memories WHERE user_id = ?", Integer.class, userId);
            stats.put("totalSessions", total != null ? total : 0);
            
            // 成功会话数
            Integer success = jdbc.queryForObject(
                "SELECT COUNT(*) FROM session_memories WHERE user_id = ? AND success = TRUE", Integer.class, userId);
            stats.put("successfulSessions", success != null ? success : 0);
            
            // 常用工具
            List<Map<String, Object>> tools = jdbc.queryForList(
                "SELECT tools_used FROM session_memories WHERE user_id = ? AND success = TRUE LIMIT 20", userId);
            Map<String, Integer> toolCounts = new HashMap<>();
            for (Map<String, Object> row : tools) {
                String toolsJson = (String) row.get("tools_used");
                List<String> toolList = parseJsonArray(toolsJson);
                for (String tool : toolList) {
                    toolCounts.merge(tool, 1, Integer::sum);
                }
            }
            stats.put("topTools", toolCounts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(5)
                .toList());
            
            return stats;
        } catch (Exception e) {
            return Collections.emptyMap();
        }
    }

    // ========== 私有方法 ==========

    private void updateUserPreferences(String userId, String problem, List<String> tools, boolean success) {
        // 防御：无真实用户上下文（NULL / 空 / 系统自动会话0 / 历史脏值"null"）时跳过偏好统计
        if (userId == null || userId.isBlank() || "0".equals(userId) || "null".equals(userId)) {
            log.debug("跳过用户偏好更新: userId={}", userId);
            return;
        }
        if (tools == null) tools = List.of();
        List<String> safeTools = tools;

        userPreferences.compute(userId, (k, existing) -> {
            if (existing == null) {
                existing = new UserPreferences();
            }
            
            // 更新常用工具
            for (String tool : safeTools) {
                existing.toolUsage.merge(tool, 1, Integer::sum);
            }
            
            // 更新问题类型偏好
            String problemType = classifyProblem(problem);
            existing.problemTypes.merge(problemType, 1, Integer::sum);
            
            // 更新成功率
            existing.totalSessions++;
            if (success) existing.successfulSessions++;
            
            return existing;
        });
        
        // 持久化到数据库
        persistUserPreferences(userId);
    }

    private UserPreferences loadUserPreferences(String userId) {
        UserPreferences prefs = new UserPreferences();
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT tool_name, usage_count FROM user_tool_preferences WHERE user_id = ?", userId);
            for (Map<String, Object> row : rows) {
                prefs.toolUsage.put((String) row.get("tool_name"), ((Number) row.get("usage_count")).intValue());
            }
        } catch (Exception e) {
            log.debug("加载用户偏好失败: {}", e.getMessage());
        }
        return prefs;
    }

    private void persistUserPreferences(String userId) {
        try {
            UserPreferences prefs = userPreferences.get(userId);
            if (prefs == null) return;
            
            for (Map.Entry<String, Integer> entry : prefs.toolUsage.entrySet()) {
                jdbc.update(
                    "INSERT INTO user_tool_preferences (user_id, tool_name, usage_count) VALUES (?, ?, ?) " +
                    "ON DUPLICATE KEY UPDATE usage_count = ?",
                    userId, entry.getKey(), entry.getValue(), entry.getValue());
            }
        } catch (Exception e) {
            log.debug("持久化用户偏好失败: {}", e.getMessage());
        }
    }

    private List<String> extractKeywords(String text) {
        List<String> keywords = new ArrayList<>();
        String[] opsKeywords = {
            "cpu", "memory", "disk", "network", "process", "service",
            "进程", "端口", "服务", "日志", "文件", "目录", "内存", "磁盘", "网络",
            "高", "低", "满", "慢", "超时", "失败", "错误", "异常", "告警"
        };
        
        String lowerText = text.toLowerCase();
        for (String keyword : opsKeywords) {
            if (lowerText.contains(keyword.toLowerCase())) {
                keywords.add(keyword);
            }
        }
        
        return keywords;
    }

    private String classifyProblem(String problem) {
        if (problem == null || problem.isBlank()) return "other";
        String lower = problem.toLowerCase();
        if (lower.contains("cpu") || lower.contains("进程")) return "performance";
        if (lower.contains("memory") || lower.contains("内存")) return "memory";
        if (lower.contains("disk") || lower.contains("磁盘") || lower.contains("文件")) return "storage";
        if (lower.contains("network") || lower.contains("网络") || lower.contains("连接")) return "network";
        if (lower.contains("service") || lower.contains("服务")) return "service";
        return "other";
    }

    private String toJsonArray(List<String> list) {
        if (list == null || list.isEmpty()) return "[]";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append("\"").append(list.get(i).replace("\"", "\\\"")).append("\"");
        }
        sb.append("]");
        return sb.toString();
    }

    private List<String> parseJsonArray(String json) {
        List<String> result = new ArrayList<>();
        if (json == null || json.isEmpty() || json.equals("[]")) return result;
        try {
            json = json.trim();
            if (json.startsWith("[") && json.endsWith("]")) {
                json = json.substring(1, json.length() - 1);
                String[] items = json.split(",");
                for (String item : items) {
                    item = item.trim().replace("\"", "");
                    if (!item.isEmpty()) result.add(item);
                }
            }
        } catch (Exception ignored) {}
        return result;
    }

    /**
     * 用户偏好
     */
    public static class UserPreferences {
        public Map<String, Integer> toolUsage = new HashMap<>();
        public Map<String, Integer> problemTypes = new HashMap<>();
        public int totalSessions = 0;
        public int successfulSessions = 0;
        
        public double getSuccessRate() {
            return totalSessions > 0 ? (double) successfulSessions / totalSessions : 0;
        }
        
        public List<String> getTopTools(int limit) {
            return toolUsage.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(limit)
                .map(Map.Entry::getKey)
                .toList();
        }
    }
}
