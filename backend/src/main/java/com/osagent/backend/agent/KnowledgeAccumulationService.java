package com.osagent.backend.agent;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;

/**
 * 知识沉淀服务
 * 从成功的诊断/修复中自动提取知识并写入知识库
 */
@Slf4j
@Service
public class KnowledgeAccumulationService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeAccumulationService.class);

    @Autowired
    private JdbcTemplate jdbc;

    /**
     * 从成功的解决方案中提取知识
     */
    public void extractKnowledgeFromSolution(String sessionId, String nodeId, 
            String problem, String solution, List<String> tools, boolean success) {
        try {
            // 生成问题签名
            String signature = generateSignature(problem);
            
            // 检查是否已存在相同模式
            Integer existing = jdbc.queryForObject(
                "SELECT COUNT(*) FROM solution_patterns WHERE problem_signature = ?", 
                Integer.class, signature);
            
            if (existing != null && existing > 0) {
                // 更新现有模式
                updatePattern(signature, success);
                log.debug("更新现有解决方案模式: {}", signature.substring(0, 8));
            } else {
                // 创建新模式
                createPattern(signature, sessionId, nodeId, problem, solution, tools, success);
                log.info("创建新解决方案模式: {}", problem.substring(0, Math.min(50, problem.length())));
            }
            
            // 如果是成功的解决方案，提取到知识库
            if (success) {
                extractToKnowledgeBase(sessionId, nodeId, problem, solution, tools);
            }
            
        } catch (Exception e) {
            log.warn("提取知识失败: {}", e.getMessage());
        }
    }

    /**
     * 检索相关知识
     */
    public List<Map<String, Object>> searchKnowledge(String query, String category, int limit) {
        try {
            String sql;
            List<Object> params = new ArrayList<>();
            
            if (category != null && !category.isEmpty()) {
                sql = "SELECT id, title, problem_pattern, solution, category, effectiveness_score, usage_count " +
                      "FROM knowledge_entries WHERE category = ? AND " +
                      "(problem_pattern LIKE ? OR title LIKE ? OR solution LIKE ?) " +
                      "ORDER BY effectiveness_score DESC, usage_count DESC LIMIT ?";
                params.add(category);
            } else {
                sql = "SELECT id, title, problem_pattern, solution, category, effectiveness_score, usage_count " +
                      "FROM knowledge_entries WHERE " +
                      "(problem_pattern LIKE ? OR title LIKE ? OR solution LIKE ?) " +
                      "ORDER BY effectiveness_score DESC, usage_count DESC LIMIT ?";
            }
            
            String likeQuery = "%" + query + "%";
            params.add(likeQuery);
            params.add(likeQuery);
            params.add(likeQuery);
            params.add(limit);
            
            return jdbc.queryForList(sql, params.toArray());
            
        } catch (Exception e) {
            log.warn("检索知识失败: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * 根据问题模式匹配知识
     */
    public List<Map<String, Object>> matchKnowledge(String problem) {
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
                whereClause.append("problem_pattern LIKE ?");
                params.add("%" + keywords.get(i) + "%");
            }
            
            String sql = "SELECT id, title, problem_pattern, solution, category, effectiveness_score " +
                        "FROM knowledge_entries WHERE " + whereClause + " " +
                        "ORDER BY effectiveness_score DESC LIMIT 5";
            
            return jdbc.queryForList(sql, params.toArray());
            
        } catch (Exception e) {
            log.warn("匹配知识失败: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * 记录知识使用
     */
    public void recordUsage(Long knowledgeId, String sessionId, boolean wasHelpful, String feedback) {
        try {
            // 记录使用
            jdbc.update(
                "INSERT INTO knowledge_usage (knowledge_id, session_id, was_helpful, feedback) VALUES (?, ?, ?, ?)",
                knowledgeId, sessionId, wasHelpful, feedback);
            
            // 更新使用次数
            jdbc.update(
                "UPDATE knowledge_entries SET usage_count = usage_count + 1, last_used_at = NOW() WHERE id = ?",
                knowledgeId);
            
            // 如果有帮助，提高有效性评分
            if (wasHelpful) {
                jdbc.update(
                    "UPDATE knowledge_entries SET effectiveness_score = LEAST(1.0, effectiveness_score + 0.05) WHERE id = ?",
                    knowledgeId);
            }
            
        } catch (Exception e) {
            log.warn("记录知识使用失败: {}", e.getMessage());
        }
    }

    /**
     * 获取热门知识
     */
    public List<Map<String, Object>> getTopKnowledge(String category, int limit) {
        try {
            String sql;
            if (category != null && !category.isEmpty()) {
                sql = "SELECT id, title, problem_pattern, effectiveness_score, usage_count " +
                      "FROM knowledge_entries WHERE category = ? " +
                      "ORDER BY effectiveness_score DESC, usage_count DESC LIMIT ?";
                return jdbc.queryForList(sql, category, limit);
            } else {
                sql = "SELECT id, title, problem_pattern, category, effectiveness_score, usage_count " +
                      "FROM knowledge_entries " +
                      "ORDER BY effectiveness_score DESC, usage_count DESC LIMIT ?";
                return jdbc.queryForList(sql, limit);
            }
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    /**
     * 手动添加知识
     */
    public Long addKnowledge(String title, String problemPattern, String solution, 
            String category, String sourceType) {
        try {
            jdbc.update(
                "INSERT INTO knowledge_entries (title, problem_pattern, solution, category, source_type) VALUES (?, ?, ?, ?, ?)",
                title, problemPattern, solution, category, sourceType);
            
            return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            
        } catch (Exception e) {
            log.warn("添加知识失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 更新知识
     */
    public boolean updateKnowledge(Long id, String title, String problemPattern, String solution) {
        try {
            int rows = jdbc.update(
                "UPDATE knowledge_entries SET title = ?, problem_pattern = ?, solution = ? WHERE id = ?",
                title, problemPattern, solution, id);
            return rows > 0;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 删除知识
     */
    public boolean deleteKnowledge(Long id) {
        try {
            int rows = jdbc.update("DELETE FROM knowledge_entries WHERE id = ?", id);
            return rows > 0;
        } catch (Exception e) {
            return false;
        }
    }

    // ========== 私有方法 ==========

    private String generateSignature(String problem) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] hash = md.digest(problem.toLowerCase().getBytes(StandardCharsets.UTF_8));
            StringBuilder hexString = new StringBuilder();
            for (byte b : hash) {
                String hex = Integer.toHexString(0xff & b);
                if (hex.length() == 1) hexString.append('0');
                hexString.append(hex);
            }
            return hexString.toString();
        } catch (Exception e) {
            return String.valueOf(problem.hashCode());
        }
    }

    private void createPattern(String signature, String sessionId, String nodeId,
            String problem, String solution, List<String> tools, boolean success) {
        try {
            String toolsJson = toJsonArray(tools);
            jdbc.update(
                "INSERT INTO solution_patterns (problem_signature, problem_description, solution_steps, tools_used, success, node_id, session_id) VALUES (?, ?, ?, ?, ?, ?, ?)",
                signature, problem, solution, toolsJson, success, nodeId, sessionId);
        } catch (Exception e) {
            log.warn("创建模式失败: {}", e.getMessage());
        }
    }

    private void updatePattern(String signature, boolean success) {
        try {
            if (success) {
                jdbc.update(
                    "UPDATE solution_patterns SET success = TRUE, time_to_resolve = 0 WHERE problem_signature = ?",
                    signature);
            }
        } catch (Exception e) {
            log.warn("更新模式失败: {}", e.getMessage());
        }
    }

    private void extractToKnowledgeBase(String sessionId, String nodeId,
            String problem, String solution, List<String> tools) {
        try {
            // 生成标题
            String title = generateTitle(problem);
            
            // 提取问题模式
            String pattern = extractPattern(problem);
            
            // 检查是否已存在类似知识
            Integer existing = jdbc.queryForObject(
                "SELECT COUNT(*) FROM knowledge_entries WHERE problem_pattern = ?",
                Integer.class, pattern);
            
            if (existing != null && existing > 0) {
                // 更新现有知识
                jdbc.update(
                    "UPDATE knowledge_entries SET effectiveness_score = LEAST(1.0, effectiveness_score + 0.1), usage_count = usage_count + 1 WHERE problem_pattern = ?",
                    pattern);
                log.debug("更新现有知识: {}", pattern);
            } else {
                // 创建新知识
                jdbc.update(
                    "INSERT INTO knowledge_entries (title, problem_pattern, solution, category, source_type, source_session_id, source_node_id, effectiveness_score) VALUES (?, ?, ?, 'fix', 'auto', ?, ?, 0.7)",
                    title, pattern, solution, sessionId, nodeId);
                log.info("创建新知识: {}", title);
            }
            
        } catch (Exception e) {
            log.warn("提取到知识库失败: {}", e.getMessage());
        }
    }

    private String generateTitle(String problem) {
        // 从问题中生成简洁的标题
        String title = problem;
        if (title.length() > 100) {
            title = title.substring(0, 100) + "...";
        }
        // 提取关键部分
        if (title.contains(":")) {
            title = title.split(":")[0];
        }
        return title.trim();
    }

    private String extractPattern(String problem) {
        // 提取问题模式关键词
        List<String> keywords = extractKeywords(problem);
        return String.join(" ", keywords);
    }

    private List<String> extractKeywords(String text) {
        List<String> keywords = new ArrayList<>();
        
        // 运维相关关键词
        String[] opsKeywords = {
            "cpu", "memory", "mem", "disk", "network", "net",
            "进程", "端口", "服务", "日志", "文件", "目录",
            "高", "低", "满", "慢", "超时", "失败", "错误",
            "重启", "启动", "停止", "kill", "start", "stop",
            "连接", "拒绝", "无法", "异常", "告警"
        };
        
        String lowerText = text.toLowerCase();
        for (String keyword : opsKeywords) {
            if (lowerText.contains(keyword.toLowerCase())) {
                keywords.add(keyword);
            }
        }
        
        return keywords;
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
}
