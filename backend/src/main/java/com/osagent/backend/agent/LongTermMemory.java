package com.osagent.backend.agent;

import com.osagent.backend.db.Db;
import com.osagent.backend.common.Jsons;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import jakarta.annotation.PostConstruct;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 长期记忆系统 - 智能体的"海马体"
 *
 * 核心能力：
 * 1. 跨会话模式学习 - 从历史交互中学习常见问题和有效解决方案
 * 2. 诊断策略有效性追踪 - 记录哪些工具/策略组合最有效
 * 3. 用户偏好学习 - 学习用户的偏好和习惯
 * 4. 知识沉淀 - 将成功的诊断经验转化为可复用模式
 */
@Component
public class LongTermMemory {

    private static final Logger log = LoggerFactory.getLogger(LongTermMemory.class);

    private final Db db;
    private final LlmGateway llm;
    private final VectorMemory vectorMemory;
    private final CrossSessionMemoryService crossSessionMemory;

    /** 内存缓存 - 应用启动时加载热点模式 */
    private final ConcurrentHashMap<String, DiagnosticPattern> hotPatterns = new ConcurrentHashMap<>();

    /** 工具效果权重 - 工具名 → 成功率 */
    private final ConcurrentHashMap<String, Double> toolWeights = new ConcurrentHashMap<>();

    /** 模式命中率统计 */
    private volatile long patternHits = 0;
    private volatile long patternMisses = 0;

    public LongTermMemory(Db db, LlmGateway llm, VectorMemory vectorMemory,
                          CrossSessionMemoryService crossSessionMemory) {
        this.db = db;
        this.llm = llm;
        this.vectorMemory = vectorMemory;
        this.crossSessionMemory = crossSessionMemory;
    }

    @PostConstruct
    public void init() {
        log.info("LongTermMemory 初始化，开始加载历史模式...");
        loadHotPatterns();
        loadToolWeights();
        log.info("长期记忆加载完成: {} 个热点模式, {} 个工具权重", hotPatterns.size(), toolWeights.size());
    }

    // ==================== 核心能力 ====================

    /**
     * 学习一次诊断经验 - 每次诊断完成后调用
     *
     * @param sessionId 会话ID
     * @param userInput 用户原始问题
     * @param intentType 意图类型
     * @param targetObjects 目标对象列表
     * @param toolsUsed 使用的工具列表
     * @param success 是否成功解决问题
     * @param finalAnswer 最终答案
     */
    public void learn(Long sessionId, String userInput, String intentType,
                      List<String> targetObjects, List<String> toolsUsed,
                      boolean success, String finalAnswer) {
        try {
            // 1. 提取问题特征
            String problemFingerprint = fingerprint(userInput, intentType, targetObjects);

            // 2. 更新诊断模式
            updatePattern(problemFingerprint, userInput, intentType, targetObjects, toolsUsed, success, finalAnswer);

            // 3. 更新工具效果权重
            updateToolWeights(toolsUsed, success);

            // 4. 持久化到数据库
            persistLearning(sessionId, problemFingerprint, userInput, intentType, targetObjects, toolsUsed, success);

            // 5. 【新增】存入向量记忆，支持语义检索
            try {
                String memoryText = "问题: " + userInput + ", 使用工具: " + String.join(",", toolsUsed) + ", 结果: " + (success ? "成功" : "失败");
                Map<String, Object> meta = new HashMap<>();
                meta.put("fingerprint", problemFingerprint);
                meta.put("intentType", intentType);
                meta.put("success", success);
                vectorMemory.store(sessionId, memoryText, "diagnosis", meta);
            } catch (Exception ex) {
                log.warn("存入向量记忆失败: {}", ex.getMessage());
            }

            log.debug("学习完成: fingerprint={} tools={} success={}", problemFingerprint, toolsUsed, success);

            // 6. 【接入】跨会话记忆 + 知识沉淀：同一问题重复出现时可跨会话召回历史解决方案
            try {
                String uid = null;
                try {
                    Object uidObj = db.opt("SELECT user_id FROM agent_sessions WHERE id = ?", sessionId)
                            .map(r -> r.get("user_id"))
                            .orElse(null);
                    // 防御：NULL / "0"(系统自动会话) / "null"(历史脏值) 均视为无用户上下文
                    if (uidObj != null) {
                        String v = String.valueOf(uidObj);
                        if (!v.isBlank() && !"0".equals(v) && !"null".equals(v)) uid = v;
                    }
                } catch (Exception ex) {
                    log.warn("查询会话用户失败: {}", ex.getMessage());
                }
                crossSessionMemory.saveSessionMemory(String.valueOf(sessionId), uid, null,
                        userInput, finalAnswer, toolsUsed, success);
            } catch (Exception ex) {
                log.warn("跨会话记忆保存失败: {}", ex.getMessage());
            }
        } catch (Exception e) {
            log.warn("学习失败: {}", e.getMessage());
        }
    }

    /**
     * 检索相似历史问题 - 用于决策参考
     *
     * @param userInput 当前用户问题
     * @param intentType 当前意图类型
     * @param targetObjects 当前目标对象
     * @return 相似历史模式，按相关度排序
     */
    public List<DiagnosticPattern> retrieveSimilar(String userInput, String intentType, List<String> targetObjects) {
        String queryFingerprint = fingerprint(userInput, intentType, targetObjects);

        // 1. 先从缓存检索（基于指纹的精确匹配）
        List<DiagnosticPattern> cached = retrieveFromCache(queryFingerprint);

        // 2. 从数据库检索更多
        List<DiagnosticPattern> fromDb = retrieveFromDb(queryFingerprint);

        // 3. 【新增】语义检索：从 VectorMemory 中检索相似历史
        List<DiagnosticPattern> semantic = retrieveSemantic(userInput);

        // 4. 合并去重
        Map<String, DiagnosticPattern> merged = new LinkedHashMap<>();
        for (DiagnosticPattern p : cached) merged.put(p.fingerprint(), p);
        for (DiagnosticPattern p : fromDb) merged.put(p.fingerprint(), p);
        for (DiagnosticPattern p : semantic) merged.putIfAbsent(p.fingerprint(), p);

        List<DiagnosticPattern> result = new ArrayList<>(merged.values());

        // 4. 按相似度和成功率排序
        result.sort((a, b) -> {
            int cmp = Double.compare(b.successRate(), a.successRate());
            if (cmp != 0) return cmp;
            return Integer.compare(b.hitCount(), a.hitCount());
        });

        // 更新命中率
        if (!result.isEmpty()) {
            patternHits++;
        } else {
            patternMisses++;
        }

        return result;
    }

    /**
     * 获取推荐工具列表 - 基于历史效果
     *
     * @param intentType 意图类型
     * @param targetObjects 目标对象
     * @return 按效果排序的工具列表
     */
    public List<String> recommendTools(String intentType, List<String> targetObjects) {
        // 1. 动态排序：按实际工具成功率排序所有已知工具
        if (!toolWeights.isEmpty()) {
            List<String> dynamicTools = toolWeights.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .map(Map.Entry::getKey)
                .limit(10)
                .toList();
            return dynamicTools;
        }

        // 2. 冷启动兜底：toolWeights 为空时使用基础映射
        Set<String> candidates = new HashSet<>();
        for (String obj : targetObjects) {
            switch (obj.toLowerCase()) {
                case "disk" -> candidates.addAll(List.of("os.disk.usage", "os.disk.find_large_files", "os.disk.inodes"));
                case "process" -> candidates.addAll(List.of("os.process.zombie_scan", "os.process.top", "os.process.list"));
                case "network" -> candidates.addAll(List.of("os.net.ports", "os.net.summary", "os.net.tcp"));
                case "service" -> candidates.addAll(List.of("os.service.status", "os.service.list"));
                case "log" -> candidates.addAll(List.of("os.log.journal_query", "os.log.tail"));
                case "memory" -> candidates.addAll(List.of("os.memory.info"));
                case "system" -> candidates.addAll(List.of("os.system.load", "os.system.uptime"));
            }
        }
        return candidates.isEmpty() ? List.of("os.disk.usage", "os.memory.info", "os.system.load") : new ArrayList<>(candidates);
    }

    /**
     * 获取工具成功率
     */
    public double getToolSuccessRate(String toolName) {
        return toolWeights.getOrDefault(toolName, 0.5);
    }

    /**
     * 语义检索：从 VectorMemory 中检索相似历史
     */
    private List<DiagnosticPattern> retrieveSemantic(String userInput) {
        try {
            List<VectorMemory.SearchResult> results = vectorMemory.search(userInput, "diagnosis", 5);
            if (results.isEmpty()) return List.of();
            List<DiagnosticPattern> patterns = new ArrayList<>();
            for (VectorMemory.SearchResult r : results) {
                String fingerprint = String.valueOf(r.metadata().getOrDefault("fingerprint", ""));
                if (!fingerprint.isBlank()) {
                    var existing = hotPatterns.get(fingerprint);
                    if (existing != null) {
                        patterns.add(existing);
                    }
                }
            }
            return patterns;
        } catch (Exception e) {
            log.warn("语义检索失败: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 获取记忆统计
     */
    public Map<String, Object> getStats() {
        return Map.of(
            "hotPatterns", hotPatterns.size(),
            "toolWeights", toolWeights.size(),
            "patternHits", patternHits,
            "patternMisses", patternMisses,
            "hitRate", patternHits + patternMisses > 0
                ? (double) patternHits / (patternHits + patternMisses)
                : 0.0
        );
    }

    // ==================== 内部方法 ====================

    /**
     * 生成问题指纹 - 用于模式匹配
     */
    private String fingerprint(String userInput, String intentType, List<String> targetObjects) {
        // 提取关键词
        String keywords = targetObjects.stream()
            .sorted()
            .collect(Collectors.joining(","));

        // 简化版指纹：意图 + 目标对象
        return intentType + "::" + keywords;
    }

    /**
     * 从缓存检索相似模式
     */
    private List<DiagnosticPattern> retrieveFromCache(String queryFingerprint) {
        List<DiagnosticPattern> result = new ArrayList<>();

        for (Map.Entry<String, DiagnosticPattern> entry : hotPatterns.entrySet()) {
            if (similar(entry.getKey(), queryFingerprint)) {
                result.add(entry.getValue());
            }
        }

        return result;
    }

    /**
     * 从数据库检索历史模式
     */
    private List<DiagnosticPattern> retrieveFromDb(String queryFingerprint) {
        try {
            List<Map<String, Object>> rows = db.list("""
                SELECT * FROM learning_memory
                WHERE pattern_fingerprint LIKE ?
                ORDER BY success_count DESC, hit_count DESC
                LIMIT 10
                """, queryFingerprint.split("::")[0] + "%");

            return rows.stream()
                .map(this::rowToPattern)
                .toList();
        } catch (Exception e) {
            log.warn("数据库检索失败: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 更新内存中的模式
     */
    private void updatePattern(String fingerprint, String userInput, String intentType,
                                List<String> targetObjects, List<String> toolsUsed,
                                boolean success, String finalAnswer) {
        hotPatterns.compute(fingerprint, (k, existing) -> {
            if (existing == null) {
                return new DiagnosticPattern(
                    fingerprint,
                    userInput.length() > 100 ? userInput.substring(0, 100) : userInput,
                    intentType,
                    new ArrayList<>(targetObjects),
                    new ArrayList<>(toolsUsed),
                    success ? 1 : 0,
                    1,
                    success ? 1.0 : 0.0,
                    System.currentTimeMillis()
                );
            } else {
                int newSuccessCount = existing.successCount() + (success ? 1 : 0);
                int newHitCount = existing.hitCount() + 1;
                double newRate = (double) newSuccessCount / newHitCount;
                return new DiagnosticPattern(
                    existing.fingerprint(),
                    existing.sampleQuestion(),
                    existing.intentType(),
                    existing.targetObjects(),
                    existing.toolsUsed(),
                    newSuccessCount,
                    newHitCount,
                    newRate,
                    System.currentTimeMillis()
                );
            }
        });
    }

    /**
     * 更新工具效果权重
     */
    private void updateToolWeights(List<String> toolsUsed, boolean success) {
        double delta = success ? 0.1 : -0.15;

        for (String tool : toolsUsed) {
            toolWeights.compute(tool, (k, existing) -> {
                double current = existing != null ? existing : 0.5;
                double updated = Math.max(0.1, Math.min(0.95, current + delta));
                return updated;
            });

            // 持久化新权重到 tool_effectiveness（防止重启后权重丢失）
            try {
                double updated = toolWeights.getOrDefault(tool, 0.5);
                db.update("""
                    INSERT INTO tool_effectiveness (tool_name, success_count, total_count, success_rate, avg_duration_ms)
                    VALUES (?, ?, ?, ?, 0)
                    ON DUPLICATE KEY UPDATE success_count = success_count + ?, total_count = total_count + 1, success_rate = ?
                    """,
                    tool, success ? 1 : 0, 1, updated, success ? 1 : 0, updated);
            } catch (Exception e) {
                log.warn("持久化工具权重失败: {} {}", tool, e.getMessage());
            }
        }
    }

    /**
     * 持久化学习结果
     */
    private void persistLearning(Long sessionId, String fingerprint, String userInput,
                                 String intentType, List<String> targetObjects,
                                 List<String> toolsUsed, boolean success) {
        try {
            String sample = userInput != null && userInput.length() > 500
                ? userInput.substring(0, 500) : userInput;
            List<String> targets = targetObjects != null ? targetObjects : List.of();
            String targetsJson = Jsons.toJson(targets);

            // 检查是否已存在
            var existing = db.opt(
                "SELECT id, success_count, hit_count FROM learning_memory WHERE pattern_fingerprint = ?",
                fingerprint
            );

            if (existing.isPresent()) {
                Map<String, Object> row = existing.get();
                int sucCount = ((Number) row.get("success_count")).intValue();
                int hitCount = ((Number) row.get("hit_count")).intValue();
                db.update("""
                    UPDATE learning_memory
                    SET success_count = ?, hit_count = ?, success_rate = ? / ?,
                        sample_question = COALESCE(sample_question, ?),
                        intent_type = COALESCE(intent_type, ?),
                        target_objects_json = COALESCE(target_objects_json, ?),
                        last_updated = CURRENT_TIMESTAMP
                    WHERE id = ?
                    """,
                    success ? sucCount + 1 : sucCount,
                    hitCount + 1,
                    success ? sucCount + 1 : sucCount,
                    hitCount + 1,
                    sample, intentType, targetsJson,
                    row.get("id")
                );
            } else {
                db.insert("""
                    INSERT INTO learning_memory
                    (pattern_fingerprint, session_id, sample_question, intent_type,
                     target_objects_json, tools_used_json, success_count, hit_count, success_rate)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    fingerprint, sessionId, sample, intentType, targetsJson,
                    Jsons.toJson(toolsUsed),
                    success ? 1 : 0, 1, success ? 1.0 : 0.0
                );
            }
        } catch (Exception e) {
            log.warn("持久化学习结果失败: {}", e.getMessage());
        }
    }

    /**
     * 加载热点模式到缓存
     */
    private void loadHotPatterns() {
        try {
            List<Map<String, Object>> rows = db.list("""
                SELECT * FROM learning_memory
                WHERE hit_count > 0
                ORDER BY success_rate DESC, hit_count DESC
                LIMIT 50
                """);

            for (Map<String, Object> row : rows) {
                DiagnosticPattern pattern = rowToPattern(row);
                hotPatterns.put(pattern.fingerprint(), pattern);
            }
        } catch (Exception e) {
            log.warn("加载热点模式失败: {}", e.getMessage());
        }
    }

    /**
     * 加载工具权重
     */
    private void loadToolWeights() {
        try {
            List<Map<String, Object>> rows = db.list("""
                SELECT tool_name, success_rate FROM tool_effectiveness
                """);

            for (Map<String, Object> row : rows) {
                Object nameObj = row.get("tool_name");
                if (nameObj == null || String.valueOf(nameObj).isBlank()) continue;
                String toolName = String.valueOf(nameObj);
                double rate = ((Number) row.getOrDefault("success_rate", 0.5)).doubleValue();
                toolWeights.put(toolName, rate);
            }
        } catch (Exception e) {
            log.warn("加载工具权重失败: {}", e.getMessage());
        }
    }

    private DiagnosticPattern rowToPattern(Map<String, Object> row) {
        String toolsJson = String.valueOf(row.getOrDefault("tools_used_json", "[]"));
        List<String> tools = parseTools(toolsJson);

        String targetsJson = String.valueOf(row.getOrDefault("target_objects_json", "[]"));
        List<String> targets = parseTargets(targetsJson);

        Object lastUpdated = row.get("last_updated");
        long lastUpdatedMs;
        if (lastUpdated instanceof java.sql.Timestamp ts) {
            lastUpdatedMs = ts.getTime();
        } else if (lastUpdated instanceof java.time.LocalDateTime ldt) {
            lastUpdatedMs = ldt.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        } else {
            lastUpdatedMs = System.currentTimeMillis();
        }

        return new DiagnosticPattern(
            String.valueOf(row.get("pattern_fingerprint")),
            String.valueOf(row.getOrDefault("sample_question", "")),
            String.valueOf(row.getOrDefault("intent_type", "QUERY")),
            targets,
            tools,
            ((Number) row.getOrDefault("success_count", 0)).intValue(),
            ((Number) row.getOrDefault("hit_count", 0)).intValue(),
            ((Number) row.getOrDefault("success_rate", 0.5)).doubleValue(),
            lastUpdatedMs
        );
    }

    private List<String> parseTools(String json) {
        try {
            Object parsed = new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, Object.class);
            if (parsed instanceof List<?> list) {
                return list.stream().map(String::valueOf).toList();
            }
        } catch (Exception ignored) {}
        return List.of();
    }

    private List<String> parseTargets(String json) {
        try {
            Object parsed = new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, Object.class);
            if (parsed instanceof List<?> list) {
                return list.stream().map(String::valueOf).toList();
            }
        } catch (Exception ignored) {}
        return List.of();
    }

    /**
     * 判断两个指纹是否相似
     */
    private boolean similar(String a, String b) {
        if (a.equals(b)) return true;

        // 同一意图类型
        String[] partsA = a.split("::");
        String[] partsB = b.split("::");
        if (partsA.length > 0 && partsB.length > 0 && partsA[0].equals(partsB[0])) {
            // 检查目标对象重叠
            if (partsA.length > 1 && partsB.length > 1) {
                Set<String> setA = new HashSet<>(List.of(partsA[1].split(",")));
                Set<String> setB = new HashSet<>(List.of(partsB[1].split(",")));
                setA.retainAll(setB);
                return !setA.isEmpty();
            }
        }
        return false;
    }

    // ==================== 数据模型 ====================

    /**
     * 诊断模式 - 代表一类问题的成功解决经验
     */
    public record DiagnosticPattern(
        String fingerprint,           // 模式指纹
        String sampleQuestion,        // 样例问题
        String intentType,            // 意图类型
        List<String> targetObjects,   // 目标对象
        List<String> toolsUsed,       // 使用的工具
        int successCount,             // 成功次数
        int hitCount,                // 命中次数
        double successRate,          // 成功率
        long lastUpdated            // 最后更新时间
    ) {}
}
