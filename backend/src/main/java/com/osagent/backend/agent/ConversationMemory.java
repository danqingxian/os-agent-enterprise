package com.osagent.backend.agent;

import com.osagent.backend.db.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 对话记忆管理增强版（参考 AgentScope 2.0 上下文管理策略）。
 *
 * 核心能力：
 * 1. 多轮对话历史构建（带 token 窗口限制）
 * 2. 长对话自动摘要压缩（超过阈值后对早期消息做 LLM 摘要）
 * 3. 记忆持久化到 agent_sessions.memory_summary
 * 4. 智能上下文窗口管理：
 *    - 按重要性排序消息（工具结果 > 助手回复 > 用户输入）
 *    - 动态估算 token 消耗
 *    - 优先保留关键信息（诊断结论、操作记录）
 *    - 早期消息自动摘要而非简单截断
 */
@Component
public class ConversationMemory {

    private static final Logger log = LoggerFactory.getLogger(ConversationMemory.class);

    /** 最多保留最近 N 条原始消息 */
    private static final int MAX_HISTORY_MESSAGES = 30;

    /** 超过此条数触发摘要压缩 */
    private static final int SUMMARY_TRIGGER_MESSAGES = 10;

    /** 估算上下文窗口上限（中文约 1.5 字符/token） */
    private static final int MAX_CONTEXT_TOKENS = 6000;

    /** 摘要后保留的消息条数 */
    private static final int MESSAGES_AFTER_SUMMARY = 8;

    /** 单条消息最大 token 数（防止异常大消息） */
    private static final int MAX_SINGLE_MESSAGE_TOKENS = 2000;

    private final Db db;
    private final LlmGateway llm;

    public ConversationMemory(Db db, LlmGateway llm) {
        this.db = db;
        this.llm = llm;
    }

    /**
     * 构建带记忆注入的 messages 数组（用于 LLM 调用）。
     * 采用智能窗口策略：优先保留重要消息，早期消息摘要压缩。
     */
    public List<Map<String, String>> buildMessages(Long sessionId, String userInput) {
        List<Map<String, String>> messages = new ArrayList<>();

        // 1. System prompt
        messages.add(Map.of("role", "system", "content", buildSystemPrompt(sessionId)));

        // 2. 注入记忆摘要
        String memorySummary = loadMemorySummary(sessionId);
        if (memorySummary != null && !memorySummary.isBlank()) {
            messages.add(Map.of("role", "system",
                "content", "【对话历史摘要】以下是之前对话的关键信息，请结合这些背景回答：\n" + memorySummary));
        }

        // 3. 加载历史消息
        List<Map<String, Object>> history = db.list(
            "select role, content from agent_messages where session_id=? order by id desc limit ?",
            sessionId, MAX_HISTORY_MESSAGES);
        Collections.reverse(history);

        // 4. 智能选择消息（按 token 窗口限制）
        List<Map<String, String>> selectedMessages = selectMessagesWithinWindow(history, userInput);

        // 5. 添加当前用户输入
        messages.addAll(selectedMessages);
        messages.add(Map.of("role", "user", "content", userInput));

        int estimatedTokens = estimateTotalTokens(messages);
        log.info("sessionId={} 构建记忆上下文: {} 条消息, 估算 {} tokens",
            sessionId, messages.size(), estimatedTokens);

        return messages;
    }

    /**
     * 智能选择消息：在 token 窗口限制内优先保留重要消息。
     *
     * 重要性排序：
     * 1. 包含诊断结论的助手消息
     * 2. 工具执行结果
     * 3. 包含建议的助手消息
     * 4. 用户问题和一般助手消息
     */
    private List<Map<String, String>> selectMessagesWithinWindow(List<Map<String, Object>> history, String currentInput) {
        List<ScoredMessage> scored = new ArrayList<>();

        for (Map<String, Object> msg : history) {
            String role = String.valueOf(msg.get("role"));
            String content = String.valueOf(msg.get("content"));
            int tokens = estimateTokens(content);

            // 跳过异常大的单条消息
            if (tokens > MAX_SINGLE_MESSAGE_TOKENS) {
                content = truncateContent(content, MAX_SINGLE_MESSAGE_TOKENS);
                tokens = MAX_SINGLE_MESSAGE_TOKENS;
            }

            double score = calculateImportance(role, content);
            scored.add(new ScoredMessage(role, content, tokens, score));
        }

        // 按重要性排序
        scored.sort((a, b) -> Double.compare(b.score, a.score));

        // 贪心选择：在 token 窗口内选择最重要的高分消息
        List<Map<String, String>> selected = new ArrayList<>();
        int usedTokens = 0;
        int currentInputTokens = estimateTokens(currentInput);
        int availableTokens = MAX_CONTEXT_TOKENS - currentInputTokens - 500; // 留 500 buffer

        for (ScoredMessage sm : scored) {
            if (usedTokens + sm.tokens <= availableTokens) {
                // 保持时间顺序，重新查找原消息位置
                selected.add(Map.of("role", mapRole(sm.role), "content", sm.content));
                usedTokens += sm.tokens;
            }
        }

        // 按时间顺序排序
        selected.sort(Comparator.comparingInt(a -> {
            for (int i = 0; i < history.size(); i++) {
                if (history.get(i).get("content").equals(a.get("content"))) {
                    return i;
                }
            }
            return 0;
        }));

        return selected;
    }

    private double calculateImportance(String role, String content) {
        double score = 0;

        // 角色权重
        switch (role.toUpperCase()) {
            case "AGENT", "ASSISTANT" -> score += 3.0;
            case "USER" -> score += 1.0;
            default -> score += 0.5;
        }

        String lower = content.toLowerCase();

        // 包含诊断结论/建议 加高分
        if (lower.contains("结论") || lower.contains("建议") || lower.contains("诊断")) {
            score += 2.0;
        }

        // 包含工具执行结果 加高分
        if (lower.contains("工具") || lower.contains("执行") || lower.contains("输出")) {
            score += 1.5;
        }

        // 包含数据/指标 加中分
        if (lower.contains("%") || lower.contains("mb") || lower.contains("gb")
            || lower.contains("cpu") || lower.contains("内存") || lower.contains("磁盘")) {
            score += 1.0;
        }

        // 闲聊内容 降分
        if (lower.contains("你好") || lower.contains("谢谢") || lower.contains("再见")) {
            score -= 1.0;
        }

        // 长消息适当加分（通常包含更多信息）
        score += Math.min(content.length() / 500.0, 1.0);

        return score;
    }

    private String truncateContent(String content, int maxTokens) {
        int chars = maxTokens * 2;
        if (content.length() <= chars) return content;
        return content.substring(0, chars) + "...(内容已截断)";
    }

    /**
     * 记忆维护：消息发送后触发
     * - 持久化 assistant 回复
     * - 检查是否需要摘要压缩
     */
    public void maintain(Long sessionId, Long runId, String assistantReply) {
        // 持久化 assistant 回复
        db.insert("insert into agent_messages(session_id,role,content,run_id) values(?,?,?,?)",
            sessionId, "ASSISTANT", assistantReply, runId);

        // 更新 token 计数
        int totalMessages = countMessages(sessionId);
        db.update("update agent_sessions set memory_token_count=? where id=?",
            estimateTokens(assistantReply), sessionId);

        // 触发摘要压缩
        if (totalMessages >= SUMMARY_TRIGGER_MESSAGES) {
            compressMemory(sessionId);
        }
    }

    /**
     * 对话摘要压缩。
     * 策略：保留最近的 MESSAGES_AFTER_SUMMARY 条消息 + 早期消息生成摘要
     */
    public void compressMemory(Long sessionId) {
        try {
            List<Map<String, Object>> allMessages = db.list(
                "select role, content from agent_messages where session_id=? order by id", sessionId);

            int total = allMessages.size();
            if (total <= MAX_HISTORY_MESSAGES / 2) return;

            // 分离早期消息和近期消息
            int compressCount = total - MESSAGES_AFTER_SUMMARY;
            if (compressCount <= 0) return;

            String conversationText = allMessages.stream()
                .limit(compressCount)
                .map(m -> String.valueOf(m.get("role")) + ": " + String.valueOf(m.get("content")))
                .collect(Collectors.joining("\n"));

            // 删除早期消息（保留最近的）
            Long earliestId = ((Number) db.one(
                "select id from agent_messages where session_id=? order by id limit 1", sessionId)
                .get("id")).longValue();
            db.update("delete from agent_messages where session_id=? and id < ?",
                sessionId, earliestId + compressCount);

            // 生成摘要
            String existingSummary = loadMemorySummary(sessionId);
            String summaryPrompt = existingSummary != null && !existingSummary.isBlank()
                ? "之前的摘要：" + existingSummary + "\n\n新增对话：\n" + conversationText
                : "对话内容：\n" + conversationText;

            String compressedSummary = llm.chat(
                "你是一个运维对话摘要助手。请将以下对话压缩为一段简洁的结构化摘要（不超过300字），" +
                "保留关键信息：用户需求、系统状态、已执行操作、诊断结论、待解决问题。" +
                "用中文输出，格式：\n" +
                "【需求】...\n【状态】...\n【操作】...\n【结论】...\n【待办】...",
                summaryPrompt);

            if (compressedSummary != null && !compressedSummary.isBlank()) {
                db.update("update agent_sessions set memory_summary=? where id=?",
                    compressedSummary, sessionId);
                log.info("sessionId={} 记忆压缩: {} 条消息 → 摘要 {} 字",
                    sessionId, compressCount, compressedSummary.length());
            }
        } catch (Exception e) {
            log.warn("sessionId={} 记忆压缩失败: {}", sessionId, e.getMessage());
        }
    }

    /**
     * 从用户首条消息中提取会话标题
     */
    public String extractTitle(String firstMessage) {
        if (firstMessage == null || firstMessage.isBlank()) return "新会话";
        if (firstMessage.length() <= 20) return firstMessage;
        try {
            String title = llm.chat(
                "你是一个标题提取助手。根据用户的运维提问，生成一个简短的中文会话标题（不超过15个字）。" +
                "只输出标题本身，不要加引号或任何额外文字。",
                "用户提问：" + firstMessage + "\n请生成标题：");
            if (title != null && !title.isBlank() && title.length() <= 30) {
                return title.trim();
            }
        } catch (Exception e) {
            log.warn("标题提取失败: {}", e.getMessage());
        }
        return firstMessage.length() > 20 ? firstMessage.substring(0, 20) + "..." : firstMessage;
    }

    private String loadMemorySummary(Long sessionId) {
        try {
            var row = db.opt("select memory_summary from agent_sessions where id=?", sessionId);
            return row.map(r -> String.valueOf(r.get("memory_summary"))).orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    private int countMessages(Long sessionId) {
        try {
            var row = db.one("select count(*) as cnt from agent_messages where session_id=?", sessionId);
            return ((Number) row.get("cnt")).intValue();
        } catch (Exception e) {
            return 0;
        }
    }

    private String mapRole(String role) {
        return switch (role.toUpperCase()) {
            case "USER" -> "user";
            case "AGENT", "ASSISTANT" -> "assistant";
            case "SYSTEM" -> "system";
            default -> "user";
        };
    }

    private String buildSystemPrompt(Long sessionId) {
        return "你是 OS Agent 智能运维助手。根据工具采集的系统数据，用中文给出专业的运维诊断分析。" +
            "分析应包含：1) 问题概述 2) 数据解读 3) 根因分析 4) 具体建议。" +
            "语言简洁专业，使用 Markdown 格式。如果上文有对话摘要，请充分参考之前的上下文。";
    }

    private int estimateTokens(String text) {
        if (text == null || text.isEmpty()) return 0;
        int chineseChars = 0, otherChars = 0;
        for (char c : text.toCharArray()) {
            if (Character.UnicodeBlock.of(c) == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || Character.UnicodeBlock.of(c) == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || Character.UnicodeBlock.of(c) == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION) {
                chineseChars++;
            } else if (!Character.isWhitespace(c)) {
                otherChars++;
            }
        }
        return (int) Math.ceil(chineseChars / 1.5 + otherChars / 4.0);
    }

    private int estimateTotalTokens(List<Map<String, String>> messages) {
        return messages.stream()
            .mapToInt(m -> estimateTokens(m.get("content")))
            .sum();
    }

    private record ScoredMessage(String role, String content, int tokens, double score) {}
}
