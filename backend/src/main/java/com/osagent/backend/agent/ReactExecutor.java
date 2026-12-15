package com.osagent.backend.agent;

import com.osagent.backend.db.Db;
import com.osagent.backend.common.Hashing;
import com.osagent.backend.common.Jsons;
import com.osagent.backend.service.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

@Component
public class ReactExecutor {

    private static final Logger log = LoggerFactory.getLogger(ReactExecutor.class);

    private final Db db;
    private final LlmGateway llm;
    private final ToolRegistryService toolRegistry;
    private final ExecutorClient executorClient;
    private final LongTermMemory memory;
    private final SafetyGatewayService safetyService;
    private final RagService ragService;
    private final VectorMemory vectorMemory;
    private final AgentTrace trace;

    private static final int MAX_ITERATIONS = 15;
    private static final int MAX_RETRIES = 3;
    /** 高危操作人工审批等待超时（秒） */
    private static final long APPROVAL_TIMEOUT_SECONDS = 1800;
    /** 工具白名单确认等待超时（秒） */
    private static final long WHITELIST_TIMEOUT_SECONDS = 300;

    private final SseHub sse;
    private final CrossSessionMemoryService crossSessionMemory;

    /** 挂起的高危审批请求: approvalId -> future(审批通过时返回执行令牌，拒绝/超时为 null) */
    private final ConcurrentHashMap<Long, CompletableFuture<String>> approvalWaiters = new ConcurrentHashMap<>();
    /** per-run 审批锁：同一 run 的多个审批请求串行化，避免并发覆盖 */
    private final ConcurrentHashMap<Long, Object> approvalLocks = new ConcurrentHashMap<>();
    /** 挂起的工具白名单确认: runId -> future(true=添加并重试, false=拒绝)（smart/multi 模式） */
    private final ConcurrentHashMap<Long, CompletableFuture<Boolean>> whitelistWaiters = new ConcurrentHashMap<>();

    /** 审批结果唤醒（由 ApprovalService 审批通过/驳回时调用）。返回 true 表示有挂起的审批被唤醒 */
    public boolean resolveApproval(Long approvalId, boolean approved, String token) {
        CompletableFuture<String> pending = approvalWaiters.get(approvalId);
        return pending != null && pending.complete(approved ? token : null);
    }

    /** 工具白名单确认结果唤醒（由 AgentController 调用）。返回 true 表示有挂起确认被唤醒 */
    public boolean resolveWhitelist(Long runId, boolean allow) {
        CompletableFuture<Boolean> f = whitelistWaiters.get(runId);
        if (f != null) {
            f.complete(allow);
            log.info("工具白名单确认已处理 runId={} allow={}", runId, allow);
            return true;
        }
        return false;
    }

    /** 判断工具执行结果是否需要"添加到 tool-proxy 白名单"确认（QEMU 下命令模板工具不在 proxy 白名单） */
    private boolean requiresWhitelist(Map<String,Object> out) {
        if (out == null) return false;
        if ("NOT_ALLOWED".equals(out.get("status"))) return true;
        Object norm = out.get("normalized");
        return norm instanceof Map<?,?> m && Boolean.TRUE.equals(m.get("requiresWhitelist"));
    }

    /** 工具不在 tool-proxy 白名单：发 whitelist_request 事件挂起等待前端"添加/拒绝"决策；添加后重试，拒绝/超时返回原失败结果 */
    private Map<String,Object> handleWhitelistRequest(ReactState state, String toolName, Map<String,Object> args, String tpl, Map<String,Object> failed) {
        Long runId = state.runId;
        sse.emit(runId, "whitelist_request", sseEvent(state, "runId", runId, "tool", toolName,
            "summary", "工具 \"" + toolName + "\" 不在宿主机执行代理白名单中"));
        CompletableFuture<Boolean> waiter = new CompletableFuture<>();
        whitelistWaiters.put(runId, waiter);
        boolean allow;
        try {
            allow = waiter.get(WHITELIST_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (Exception e) {
            allow = false;
        } finally {
            whitelistWaiters.remove(runId);
        }
        if (!allow) {
            sse.emit(runId, "evidence", sseEvent(state, "runId", runId, "step", "EXECUTING", "type", "tool_exec",
                "summary", "⛔ 已拒绝将工具加入白名单: " + toolName, "detail", Map.of("tool", toolName, "status", "DENIED", "reason", "用户拒绝添加白名单")));
            return failed;
        }
        executorClient.proxyWhitelistAdd(toolName);
        sse.emit(runId, "evidence", sseEvent(state, "runId", runId, "step", "EXECUTING", "type", "tool_exec",
            "summary", "✅ 已添加白名单，重试工具: " + toolName, "detail", Map.of("tool", toolName, "status", "RETRYING")));
        return executorClient.execute(runId, state.nodeId, toolName, args, state.approvalToken, false, tpl);
    }

    public ReactExecutor(Db db, LlmGateway llm, ToolRegistryService toolRegistry,
                        ExecutorClient executorClient, LongTermMemory memory,
                        SafetyGatewayService safetyService, RagService ragService,
                        VectorMemory vectorMemory, AgentTrace trace, SseHub sse,
                        CrossSessionMemoryService crossSessionMemory) {
        this.db = db;
        this.llm = llm;
        this.toolRegistry = toolRegistry;
        this.executorClient = executorClient;
        this.memory = memory;
        this.safetyService = safetyService;
        this.ragService = ragService;
        this.vectorMemory = vectorMemory;
        this.trace = trace;
        this.sse = sse;
        this.crossSessionMemory = crossSessionMemory;
    }

    public ExecutionResult execute(Long runId, Long sessionId, String userInput, Long nodeId, boolean useKnowledge) {
        return execute(runId, sessionId, userInput, nodeId, useKnowledge, null, null);
    }

    public ExecutionResult execute(Long runId, Long sessionId, String userInput, Long nodeId, boolean useKnowledge,
            String subtaskId) {
        return execute(runId, sessionId, userInput, nodeId, useKnowledge, subtaskId, null);
    }

    public ExecutionResult execute(Long runId, Long sessionId, String userInput, Long nodeId, boolean useKnowledge,
            String subtaskId, java.util.Set<String> allowedTools) {
        log.info("ReActExecutor 开始执行 runId={} sessionId={} subtaskId={}", runId, sessionId, subtaskId);

        ExecutionResult result = new ExecutionResult();
        result.runId = runId;
        result.sessionId = sessionId;

        // 【新增】开始链路追踪
        String traceId = trace.beginTrace(runId, sessionId, userInput);

        ReactState state = new ReactState();
        state.runId = runId;
        state.sessionId = sessionId;
        state.userInput = userInput;
        state.nodeId = nodeId;
        state.useKnowledge = useKnowledge;
        state.subtaskId = subtaskId;
        state.allowedTools = allowedTools;
        state.iteration = 0;
        state.goal = userInput;
        state.toolsUsed = new ArrayList<>();
        state.observations = new ArrayList<>();
        state.reflectionHistory = new ArrayList<>();
        state.traceId = traceId;

        // ReAct 过程快照收集（用于持久化回放）
        List<Map<String, Object>> thinkingSteps = new ArrayList<>();
        List<Map<String, Object>> thinkingCards = new ArrayList<>();

        // 【安全·第1层】输入风险检测：关键词 + 动态策略，与普通模式对齐
        try {
            Map<String, Object> inputRisk = safetyService.inspectInput(runId, userInput);
            sse.emit(runId, "evidence", sseEvent(state, "runId", runId, "step", "INPUT_CHECKING", "type", "input_check",
                "summary", "输入安全检查: " + inputRisk.getOrDefault("decision", "ALLOW"), "detail", inputRisk));
            thinkingSteps.add(Map.of("key", "INPUT_CHECKING", "label", "输入安全检查", "status", "done"));
            thinkingCards.add(Map.of("step", "INPUT_CHECKING", "type", "input_check",
                "summary", "输入安全检查: " + inputRisk.getOrDefault("decision", "ALLOW")));
            if ("BLOCK".equals(inputRisk.get("decision"))) {
                log.warn("runId={} 输入被安全策略阻断", runId);
                result.success = false;
                result.blocked = true;
                result.finalAnswer = "请求命中高危策略，已阻断。安全替代：仅执行只读诊断，不做系统变更。";
                thinkingSteps.add(Map.of("key", "BLOCKED", "label", "命中高危策略，已阻断", "status", "failed"));
                result.thinkingJson = Map.of("steps", thinkingSteps, "cards", thinkingCards);
                trace.endTrace(traceId, false, result.finalAnswer);
                return result;
            }
        } catch (Exception e) {
            log.warn("输入风险检测失败，继续执行: {}", e.getMessage());
        }

        while (!state.isTerminated && state.iteration < MAX_ITERATIONS) {
            if (Thread.currentThread().isInterrupted()) {
                log.info("ReAct 执行被中断 runId={}", runId);
                result.success = false;
                result.finalAnswer = "任务已被用户取消。";
                break;
            }
            state.iteration++;
            log.info("ReAct循环 第 {} 轮", state.iteration);

            try {
                // SSE: 通知前端进入推理阶段
                sse.emit(runId, "status", sseEvent(state, "runId", runId, "status", "R" + state.iteration + "_REASON"));
                sse.emit(runId, "evidence", sseEvent(state, "runId", runId, "step", "R" + state.iteration + "_REASON", "type", "react", "summary", "💭 第" + state.iteration + "轮推理中..."));

                Thought thought = reason(state);
                state.currentThought = thought;
                // 【新增】记录推理步骤
                trace.recordReason(traceId, state.iteration, thought.action, thought.toolName, thought.reason, thought.confidence);
                log.info("推理结果: action={} reason={}", thought.action, thought.reason);
                // SSE: 推理完成，发送详情
                sse.emit(runId, "evidence", sseEvent(state, "runId", runId, "step", "R" + state.iteration + "_REASON",
                    "type", "react", "summary", "推理: " + (thought.reason != null && thought.reason.length() > 80 ? thought.reason.substring(0, 80) + "..." : thought.reason)));
                thinkingSteps.add(Map.of("key", "R" + state.iteration + "_REASON", "label", "第" + state.iteration + "轮 推理", "status", "done"));
                thinkingCards.add(Map.of("step", "R" + state.iteration + "_REASON", "type", "react", "summary", "推理: " + truncate(thought.reason, 120)));

                Observation observation = act(state, thought);
                state.observations.add(observation);
                // 【新增】记录行动步骤
                trace.recordAct(traceId, state.iteration, observation.toolName, observation.success, observation.duration, observation.message);
                // SSE: 发送行动结果
                sse.emit(runId, "status", sseEvent(state, "runId", runId, "status", "R" + state.iteration + "_ACT"));
                sse.emit(runId, "evidence", sseEvent(state, "runId", runId, "step", "R" + state.iteration + "_ACT",
                    "type", "react", "summary", (observation.toolName != null ? "执行: " + observation.toolName : "无需工具") + (observation.success ? " ✓" : " ✗")));
                thinkingSteps.add(Map.of("key", "R" + state.iteration + "_ACT", "label", "第" + state.iteration + "轮 行动", "status", observation.success ? "done" : "failed"));
                thinkingCards.add(Map.of("step", "R" + state.iteration + "_ACT", "type", observation.toolName != null ? "tool_exec" : "react",
                    "summary", (observation.toolName != null ? "执行: " + observation.toolName : "无需工具") + (observation.success ? " ✓" : " ✗")));

                Reflection reflection = observe(state, observation);
                state.reflectionHistory.add(reflection);
                // 【新增】记录观察步骤
                trace.recordObserve(traceId, state.iteration, reflection.success, reflection.goalProgress, reflection.analysis);
                sse.emit(runId, "status", sseEvent(state, "runId", runId, "status", "R" + state.iteration + "_OBSERVE"));
                sse.emit(runId, "evidence", sseEvent(state, "runId", runId, "step", "R" + state.iteration + "_OBSERVE",
                    "type", "react", "summary", "观察: " + (reflection.analysis != null && reflection.analysis.length() > 60 ? reflection.analysis.substring(0, 60) + "..." : reflection.analysis != null ? reflection.analysis : "分析中...")));
                thinkingSteps.add(Map.of("key", "R" + state.iteration + "_OBSERVE", "label", "第" + state.iteration + "轮 观察", "status", "done"));
                thinkingCards.add(Map.of("step", "R" + state.iteration + "_OBSERVE", "type", "react", "summary", "观察: " + truncate(reflection.analysis, 120)));

                Decision decision = decide(state, reflection);
                state.lastDecision = decision;
                // 【新增】记录决策步骤
                trace.recordDecide(traceId, state.iteration, decision.action, decision.reason);
                sse.emit(runId, "status", sseEvent(state, "runId", runId, "status", "R" + state.iteration + "_DECIDE"));
                sse.emit(runId, "evidence", sseEvent(state, "runId", runId, "step", "R" + state.iteration + "_DECIDE",
                    "type", "react", "summary", "决策: " + decision.action + (decision.reason != null ? " - " + (decision.reason.length() > 40 ? decision.reason.substring(0, 40) + "..." : decision.reason) : "")));
                thinkingSteps.add(Map.of("key", "R" + state.iteration + "_DECIDE", "label", "第" + state.iteration + "轮 决策", "status", "done"));
                thinkingCards.add(Map.of("step", "R" + state.iteration + "_DECIDE", "type", "react",
                    "summary", "决策: " + decision.action + " - " + truncate(decision.reason, 100)));

                switch (decision.action) {
                    case "CONTINUE" -> { continue; }
                    case "FINISH" -> {
                        state.isTerminated = true;
                        // 【失败状态修复】工具调用失败但 LLM 仍选择完成时，任务标记失败（前端可直观识别，不再显示"已完成"）
                        boolean toolFailed = state.observations.stream()
                            .anyMatch(o -> o.toolName != null && !o.toolName.isBlank() && !o.success);
                        result.success = !toolFailed;
                        String verifiedAnswer = decision.finalAnswer;
                        if (verifiedAnswer == null || verifiedAnswer.isBlank()) {
                            verifiedAnswer = "分析已完成，但未能生成详细的诊断报告。请查看收集到的证据。";
                        }
                        if (toolFailed) {
                            verifiedAnswer = "⚠️ 部分工具调用失败，本次任务未完全成功，结果仅供参考：\n\n" + verifiedAnswer;
                        }
                        try {
                            String warning = verifyAnswer(verifiedAnswer, state.observations);
                            if (!warning.isBlank()) verifiedAnswer += warning;
                        } catch (Exception e) { log.warn("幻觉检测失败: {}", e.getMessage()); }
                        result.finalAnswer = verifiedAnswer;
                        // 提取 RAG 引用元数据（仅当用户启用知识库时）
                        if (state.useKnowledge) {
                        try {
                            var ragResults = ragService.getLastSearchResults();
                            // 兜底：如果缓存为空，重新检索
                            if (ragResults.isEmpty()) {
                                ragService.retrieveAsContext(state.userInput, 5);
                                ragResults = ragService.getLastSearchResults();
                            }
                            for (int i = 0; i < ragResults.size(); i++) {
                                var r = ragResults.get(i);
                                Map<String, Object> cit = new LinkedHashMap<>();
                                cit.put("index", i + 1);
                                cit.put("chunkId", r.chunkId());
                                cit.put("docTitle", r.docTitle());
                                cit.put("kbId", r.kbId());
                                cit.put("section", r.section() != null ? r.section() : "");
                                cit.put("score", Math.round(r.score() * 100) / 100.0);
                                cit.put("snippet", r.content().length() > 500 ? r.content().substring(0, 500) + "..." : r.content());
                                result.citations.add(cit);
                            }
                        } catch (Exception e) { log.warn("提取引用失败: {}", e.getMessage()); }
                        }
                    }
                    case "CLARIFY" -> {
                        state.isTerminated = true;
                        result.success = true;
                        String q = decision.finalAnswer != null ? decision.finalAnswer
                            : "能否进一步说明你的需求？具体想了解哪方面的信息？";
                        result.finalAnswer = "【需要确认】" + q;
                        result.needsUserInput = true;
                    }
                    case "RETRY" -> {
                        state.retries++;
                        if (state.retries >= MAX_RETRIES) {
                            state.isTerminated = true;
                            result.success = false;
                            result.finalAnswer = "已尝试 " + MAX_RETRIES + " 次仍未成功，建议人工介入";
                        }
                    }
                    case "ESCALATE" -> {
                        state.isTerminated = true;
                        result.success = false;
                        result.finalAnswer = decision.finalAnswer;
                    }
                    case "REPLAN" -> {
                        state.currentPlan = null;
                        state.retries++; // 重规划也计入重试次数，防止无限循环
                    }
                }

            } catch (Exception e) {
                log.error("ReAct循环第{}轮异常: {}", state.iteration, e.getMessage(), e);
                state.errors.add(e.getMessage());
                state.retries++;
                if (state.retries >= MAX_RETRIES) {
                    state.isTerminated = true;
                    result.success = false;
                    result.finalAnswer = "执行过程中发生错误: " + e.getMessage();
                }
            }
        }

        if (!state.isTerminated) {
            result.success = false;
            result.finalAnswer = "已达到最大迭代次数(" + MAX_ITERATIONS + ")，任务未完成";
        }

        // ReAct 过程快照（用于持久化回放）
        result.thinkingJson = Map.of("steps", thinkingSteps, "cards", thinkingCards);

        // 【新增】结束链路追踪
        trace.endTrace(traceId, result.success, result.finalAnswer);

        memory.learn(sessionId, userInput, "QUERY",
                extractTargets(userInput), state.toolsUsed,
                result.success, result.finalAnswer);

        log.info("ReActExecutor 完成 runId={} success={}", runId, result.success);
        return result;
    }

    private Thought reason(ReactState state) {
        List<String> targets = extractTargets(state.userInput);
        List<LongTermMemory.DiagnosticPattern> similarPatterns =
                memory.retrieveSimilar(state.userInput, "QUERY", targets);

        // 构建可读的工具列表（名称+描述+分类+参数schema），让 LLM 清楚知道哪些工具可用、参数名是什么。
        // 此前只给名称+标题+分类，LLM 看不到 input_schema 会瞎猜参数名（如把 os.config.replace 的
        // path/oldText/newText 猜成 configFile/oldString、config/old、replace/with），导致工具必失败。
        StringBuilder toolListBuilder = new StringBuilder();
        for (Map<String, Object> t : toolRegistry.list(true)) {
            // 按账号权限过滤：无权限的工具不展示给 LLM（避免规划无权工具）
            if (state.allowedTools != null && !state.allowedTools.contains(String.valueOf(t.get("name")))) continue;
            toolListBuilder.append("- **").append(t.get("name")).append("**: ")
                .append(t.get("title")).append(" [").append(t.get("category")).append("]");
            Object schema = t.get("input_schema");
            if (schema != null && !String.valueOf(schema).isBlank()
                && !"{}".equals(String.valueOf(schema)) && !"null".equals(String.valueOf(schema))) {
                toolListBuilder.append("  参数: ").append(schema);
            }
            toolListBuilder.append("\n");
        }
        String toolList = toolListBuilder.toString();

        // 构建历史推荐工具提示（仅提示，不覆盖 LLM 选择）
        String historyHint = "";
        if (!similarPatterns.isEmpty() && similarPatterns.get(0).successRate() > 0.7) {
            List<String> recs = memory.recommendTools("QUERY", targets);
            List<String> validRecs = new ArrayList<>();
            for (String r : recs) {
                if (toolRegistry.get(r) != null) validRecs.add(r);
            }
            if (!validRecs.isEmpty()) {
                historyHint = "\n历史成功经验推荐工具（仅作参考，请自行判断是否适用）: " + String.join(", ", validRecs) + "\n";
            }
        }

        // 跨会话历史记忆召回（仅第一轮注入，避免上下文膨胀；供 LLM 参考以往诊断的方案）
        String crossSessionHint = "";
        if (state.iteration == 1) {
            try {
                List<Map<String, Object>> mems = crossSessionMemory.retrieveRelevantMemories(
                        state.userInput, state.nodeId == null ? null : String.valueOf(state.nodeId), 3);
                if (!mems.isEmpty()) {
                    StringBuilder sb = new StringBuilder("\n## 跨会话历史经验（来自以往诊断，仅作参考）\n");
                    int idx = 1;
                    for (Map<String, Object> mem : mems) {
                        String problem = String.valueOf(mem.getOrDefault("problem", ""));
                        String solution = String.valueOf(mem.getOrDefault("solution", ""));
                        String tools = String.valueOf(mem.getOrDefault("tools_used", ""));
                        if (problem.length() > 120) problem = problem.substring(0, 120) + "...";
                        if (solution.length() > 400) solution = solution.substring(0, 400) + "...";
                        sb.append(idx++).append(". 历史问题: ").append(problem)
                          .append("\n   当时解决方案: ").append(solution)
                          .append("\n   使用工具: ").append(tools).append("\n");
                    }
                    crossSessionHint = sb.toString();
                }
            } catch (Exception e) {
                log.warn("跨会话记忆召回失败: {}", e.getMessage());
            }
        }

        // 会话内记忆摘要注入（仅第一轮）：同一会话的后续追问（如"继续""需要"）依赖此上下文，
        // 否则 LLM 因输入过短检索不到跨会话记忆而表现为"失忆"（不知道上一轮在做什么）
        String sessionMemoryHint = "";
        if (state.iteration == 1 && state.sessionId != null && state.sessionId > 0) {
            try {
                var row = db.opt("select memory_summary from agent_sessions where id=?", state.sessionId);
                if (row.isPresent() && row.get().get("memory_summary") != null) {
                    String mem = String.valueOf(row.get().get("memory_summary"));
                    if (!mem.isBlank() && !"null".equals(mem)) {
                        sessionMemoryHint = "\n## 当前会话历史摘要（来自上一轮对话记忆，同一会话内的追问应承接此上下文，而非当作新对话）\n" + mem + "\n";
                    }
                }
            } catch (Exception e) {
                log.warn("会话记忆摘要注入失败: {}", e.getMessage());
            }
        }

        // 对话历史消息注入（仅第一轮）：直接从 agent_messages 加载最近几轮用户/助手消息，
        // 解决 memory_summary 尚未生成（消息数<10）时的"失忆"问题，确保同一会话内追问能承接上下文
        String conversationHistory = "";
        if (state.iteration == 1 && state.sessionId != null && state.sessionId > 0) {
            conversationHistory = loadConversationHistory(state.sessionId, 8);
            if (!conversationHistory.isBlank()) {
                conversationHistory = "\n## 本会话最近对话历史（务必承接，尤其是【继续/需要/再试/改为...】等简短的追问）\n" + conversationHistory + "\n";
            }
        }

        // 用户历史偏好召回（仅第一轮；基于 user_tool_preferences 统计，辅助工具选择）
        String userPrefHint = "";
        if (state.iteration == 1) {
            try {
                Object uidObj = db.opt("SELECT user_id FROM agent_sessions WHERE id = ?", state.sessionId)
                        .map(r -> r.get("user_id"))
                        .orElse(null);
                String uid = uidObj != null ? String.valueOf(uidObj) : null;
                if (uid != null && !uid.isBlank() && !"0".equals(uid) && !"null".equals(uid)) {
                    var prefs = crossSessionMemory.getUserPreferences(uid);
                    List<String> topTools = prefs.getTopTools(5);
                    if (!topTools.isEmpty()) {
                        StringBuilder sb = new StringBuilder("\n## 该用户历史常用工具（基于以往诊断统计，仅作参考）\n");
                        sb.append("常用工具: ").append(String.join(", ", topTools))
                          .append("；历史诊断成功率: ")
                          .append(String.format("%.0f%%", prefs.getSuccessRate() * 100)).append("\n");
                        userPrefHint = sb.toString();
                    }
                }
            } catch (Exception e) {
                log.warn("用户偏好召回失败: {}", e.getMessage());
            }
        }

        String userPrompt = """
            你是智能运维助手（OS Agent），正在执行 ReAct（推理-行动）循环。根据当前状态分析并决定下一步行动。

            ## 你的任务
            基于用户问题、已收集的证据和历史模式，从以下四种行动中选择最合适的一种。

            ## 行动类型与判据

            ### USE_TOOL（调用工具获取更多信息）
            **何时选择**：
            - 尚未获得回答用户问题所需的足够数据
            - 需要验证某个诊断假设
            - 当前信息不足以给出可靠的最终回答
            - 用户的问题涉及多个方面，需要逐项收集数据

            **何时不选**：
            - 已经获取了所有需要的信息 → 选 FINISH
            - 之前调用同一工具已失败 2 次以上 → 选 ESCALATE 或换工具
            - 用户问题本身就很明确，不需要额外数据 → 选 FINISH

            ### FINISH（结束分析，给出最终回答）
            **何时选择**：
            - 已收集到足够证据来完整回答用户问题
            - 工具执行结果明确给出了答案（如：磁盘使用率95%已在输出中）
            - 用户问的是简单问题，不需要深度分析
            - 已尝试了主要路径且获得了有意义的数据
            
            **何时不选**：
            - 证据仍然不足，回答会包含大量推测 → 继续 USE_TOOL
            - 关键工具执行失败且没有替代数据 → 选 ESCALATE
            
            ### CLARIFY（需要用户澄清）
            **何时选择**：
            - 用户问题含糊不清，无法确定具体要诊断什么
            - 多个可能的解释方向，需要用户选择一个
            - 用户提到了"那个服务"但未指明具体名称
            
            **何时不选**：
            - 可以通过工具调用自行推断出用户意图 → USE_TOOL
            - 问题本身很明确 → FINISH
            
            ### ESCALATE（升级/无法处理）
            **何时选择**：
            - 所有尝试的工具都失败了（≥3次重试）
            - 用户请求的操作需要更高权限
            - 问题超出运维助手的能力范围

            ## 置信度评分指南
            - 0.9-1.0: 非常确定，有明确证据支持
            - 0.7-0.9: 比较确定，推理清晰
            - 0.5-0.7: 中等确定，有一定依据
            - 0.3-0.5: 不太确定，需要更多数据
            - <0.3: 不确定，应优先选 USE_TOOL 而非冒险给出结论

            ## 示例
            示例1（刚收到问题）：
            用户问题: "磁盘空间不足怎么办？"，证据0条，工具0个
            → {"action":"USE_TOOL","toolName":"os.disk.usage","toolArgs":{},"reason":"先获取磁盘使用率数据","confidence":0.9}

            示例2（已收集足够证据）：
            用户问题: "磁盘空间不足怎么办？"，证据5条，工具已用: os.disk.usage, os.disk.find_large_files
            → {"action":"FINISH","toolName":"","toolArgs":null,"reason":"已获得磁盘使用率和大文件列表，可给出清理建议","confidence":0.85}

            示例3（用户意图不明）：
            用户问题: "帮我看看那个服务"，证据0条
            → {"action":"CLARIFY","toolName":"","toolArgs":null,"reason":"未指定具体服务名称","confidence":0.9,"clarifyQuestion":"请问您想查看哪个服务的状态？比如nginx、mysql还是其他服务？"}

            ## 当前状态
            - 用户问题: {USER_INPUT}
            - 已执行工具: {TOOLS_USED}
            - 已收集证据: {EVIDENCE_COUNT}条
            - 历史成功模式: {PATTERN_COUNT}个

            ## 可用工具（只能从以下列表中选择，不得使用不存在的工具）
            {TOOL_LIST}
            {HISTORY_HINT}
            {CONVERSATION_HISTORY}
            {CROSS_SESSION_HINT}
            {SESSION_MEMORY_HINT}
            {USER_PREF_HINT}
            ## 重要提醒
            1. **只能使用上面列出的工具**，不要编造或猜测不存在的工具名
            2. 如果已有明确证据，勇敢选 FINISH，不要无休止地收集数据
            3. 历史成功经验仅作参考，需自行判断当前场景是否适用
            4. 避免对同一问题反复调用同一工具
            4b. **用户明确要求执行变更（删除/修改/重启/安装/清理等）时，必须 USE_TOOL 调用对应的变更工具（os.file.delete 删单文件 / os.file.rmtree 删目录 / os.config.replace 改配置 / os.service.restart 重启 / os.pkg.install 安装）实际执行**，禁止只做只读检查+给建议而不执行；高危变更会走人工审批，审批通过后执行
            5. 工具调用的 path/file 等路径参数必须逐字复制自上一轮工具（os.file.locate / os.file.read / os.disk.find_large_files / os.file.list）返回的绝对路径，严禁简化目录、省略前缀或按经验猜测路径（如把 /data/root/trae-store/.trae-cn-server/manager-logs 误写成 /var/manager-logs）
            5b. os.config.replace / os.file.edit 等工具的 oldText / diff / SEARCH 等**内容参数**必须逐字复制自 os.file.read 的**最近一次输出**中的实际内容（含标签/URL/域名），**严禁凭训练知识或印象构造**（如把 repo.huaweicloud.com 记成 mirrors.huaweicloud.com、把 <mirrorOf>*</mirrorOf> 写成 central）；若尚未读取或内容不确定，先调用 os.file.read 再替换
            6. 删除**目录**（整个文件夹）必须用 os.file.rmtree，删除**单个文件**才用 os.file.delete；删除前先用 os.file.list + os.file.du 枚举并确认大小和真实路径，严禁凭印象猜目录名（如 stable-1.0 这类）或猜父目录
            7. 删除"软件版本目录"（同一父目录下多版本并存，如 stable-*）前必须先识别新旧：os.file.list 列出父目录全部版本 + os.process.list 找出进程正在引用的版本，旧版本=列表中未被任何进程 cmdline 引用的版本；只删旧版本，必须保留进程正在引用的版本
            8. 只输出有效JSON，不要带markdown代码块标记""";
        userPrompt = userPrompt
            .replace("{USER_INPUT}", state.userInput)
            .replace("{TOOLS_USED}", Jsons.toJson(state.toolsUsed))
            .replace("{EVIDENCE_COUNT}", String.valueOf(state.observations.size()))
            .replace("{PATTERN_COUNT}", String.valueOf(similarPatterns.size()))
            .replace("{TOOL_LIST}", toolList)
            .replace("{HISTORY_HINT}", historyHint)
            .replace("{CONVERSATION_HISTORY}", conversationHistory)
            .replace("{CROSS_SESSION_HINT}", crossSessionHint)
            .replace("{SESSION_MEMORY_HINT}", sessionMemoryHint)
            .replace("{USER_PREF_HINT}", userPrefHint);

        Map<String, Object> result = llm.chatForJson("", userPrompt);

        Thought thought = new Thought();
        thought.action = String.valueOf(result.getOrDefault("action", "USE_TOOL"));
        thought.toolName = String.valueOf(result.getOrDefault("toolName", ""));
        thought.toolArgs = (Map<String, Object>) result.getOrDefault("toolArgs", Map.of());
        thought.reason = String.valueOf(result.getOrDefault("reason", "未提供理由"));
        thought.confidence = ((Number) result.getOrDefault("confidence", 0.7)).doubleValue();
        thought.clarifyQuestion = String.valueOf(result.getOrDefault("clarifyQuestion", ""));

        return thought;
    }

    private Observation act(ReactState state, Thought thought) {
        Observation observation = new Observation();
        observation.iteration = state.iteration;
        observation.action = thought.action;

        switch (thought.action) {
            case "USE_TOOL" -> {
                String toolName = thought.toolName;
                Map<String, Object> args = thought.toolArgs;

                if (toolName.isBlank()) {
                    observation.success = false;
                    observation.message = "未指定工具";
                    return observation;
                }

                Map<String, Object> tool = toolRegistry.get(toolName);
                if (tool == null) {
                    observation.success = false;
                    observation.message = "工具不存在: " + toolName;
                    return observation;
                }

                // 账号权限校验：当前用户无权调用的工具直接拒绝（最小权限代理执行）
                if (state.allowedTools != null && !state.allowedTools.contains(toolName)) {
                    observation.success = false;
                    observation.message = "当前账号无权调用该工具（权限范围限制）: " + toolName;
                    return observation;
                }

                Map<String, Object> safetyCheck = safetyService.validateToolCall(
                        state.runId, tool, args);
                if ("BLOCK".equals(safetyCheck.get("decision"))) {
                    observation.success = false;
                    observation.message = "工具调用被安全策略阻断: " + safetyCheck.get("matchedPolicies");
                    sse.emit(state.runId, "evidence", sseEvent(state, "runId", state.runId, "step", "SAFETY_CHECKING",
                        "type", "safety", "summary", "⛔ 工具被策略阻断: " + toolName, "detail", safetyCheck));
                    return observation;
                }
                // 【安全·第2层】变更类工具追加 LLM 语义审查（补充关键词策略的盲区）
                if (safetyService.isChangeTool(tool)) {
                    Map<String, Object> llmCheck = safetyService.llmSafetyReview(state.runId, tool, args);
                    sse.emit(state.runId, "evidence", sseEvent(state, "runId", state.runId, "step", "SAFETY_CHECKING",
                        "type", "safety", "summary", "🧠 LLM语义审查(" + toolName + "): " + llmCheck.getOrDefault("decision", "ALLOW"),
                        "detail", llmCheck));
                    if ("BLOCK".equals(llmCheck.get("decision"))) {
                        observation.success = false;
                        observation.message = "LLM安全审查未通过，已跳过: " + llmCheck.getOrDefault("reason", "存在风险");
                        return observation;
                    }
                    if ("APPROVAL_REQUIRED".equals(llmCheck.get("decision"))) {
                        safetyCheck = new LinkedHashMap<>(safetyCheck);
                        safetyCheck.put("decision", "APPROVAL_REQUIRED");
                    }
                }
                // 【安全·第3层】高危操作人工审批：挂起等待审批，通过后才执行（与普通模式对齐）
                if ("APPROVAL_REQUIRED".equals(safetyCheck.get("decision"))) {
                    Object lock = approvalLocks.computeIfAbsent(state.runId, k -> new Object());
                    synchronized (lock) {
                        String approvalToken = waitForApproval(state, tool, args, safetyCheck);
                        if (approvalToken == null) {
                            observation.success = false;
                            observation.message = "高危操作未获审批，已跳过: " + toolName;
                            return observation;
                        }
                        state.approvalToken = approvalToken;
                    }
                }

                log.info("执行工具: {} args={}", toolName, args);
                String tpl = tool.get("template") != null ? String.valueOf(tool.get("template")) : null;
                Map<String, Object> result;
                if (ExecutorClient.isStreamingTool(toolName)) {
                    // 安装/部署等长时任务：流式推送执行日志到前端，完成后返回结果供下一轮规划
                    result = executorClient.executeStream(state.runId, state.nodeId, toolName, args,
                            state.approvalToken, false, tpl,
                            line -> sse.emit(state.runId, "tool_log", sseEvent(state, "runId", state.runId, "text", line)));
                } else {
                    result = executorClient.execute(
                            state.runId, state.nodeId, toolName, args, state.approvalToken, false, tpl);
                }

                // 工具不在 tool-proxy 白名单：挂起等待前端"添加/拒绝"，添加后重试
                if (requiresWhitelist(result)) {
                    result = handleWhitelistRequest(state, toolName, args, tpl, result);
                }

                observation.toolName = toolName;
                observation.toolArgs = args;
                observation.success = "SUCCESS".equals(result.get("status"));
                observation.output = String.valueOf(result.getOrDefault("stdout", ""));
                observation.error = String.valueOf(result.getOrDefault("stderr", ""));
                observation.duration = ((Number) result.getOrDefault("durationMs", 0)).longValue();
                observation.message = observation.success ? "执行成功" : "执行失败";

                // 【审计】工具调用落库 tool_invocations（与普通模式对齐）
                persistInvocation(state, tool, args, result);

                if (!state.toolsUsed.contains(toolName)) {
                    state.toolsUsed.add(toolName);
                }
            }
            case "FINISH", "CLARIFY", "ESCALATE" -> {
                observation.success = true;
                observation.message = "无需执行工具";
            }
        }

        return observation;
    }

    /** 创建高危审批单并挂起等待审批结果；审批通过返回执行令牌，拒绝/超时返回 null */
    private String waitForApproval(ReactState state, Map<String,Object> tool, Map<String,Object> args, Map<String,Object> safetyCheck) {
        Long runId = state.runId;
        try {
            Long userId = 1L;
            try {
                Map<String,Object> run = db.one("select user_id from agent_runs where id=?", runId);
                if (run != null && run.get("user_id") != null) userId = ((Number) run.get("user_id")).longValue();
            } catch (Exception ignored) {}
            // 权限兜底：账号无权调用的工具即使走到审批也不放行（防止 allowedTools 为 null 的调用路径绕过最小权限代理执行）
            if (state.allowedTools != null && !state.allowedTools.contains(String.valueOf(tool.get("name")))) {
                sse.emit(runId, "evidence", sseEvent(state, "runId", runId, "step", "SAFETY_CHECKING", "type", "safety",
                    "summary", "⛔ 当前账号无权调用工具，已拒绝: " + tool.get("name"), "detail", Map.of("tool", tool.get("name"), "status", "DENIED", "reason", "账号权限范围限制")));
                return null;
            }
            // 无变更工具执行权限账号（未授予 tool:exec:change，如 operator）发起的高危操作：直接拒绝，不进入待审批队列
            if (!hasPerm(userId, "tool:exec:change")) {
                sse.emit(runId, "evidence", sseEvent(state, "runId", runId, "step", "SAFETY_CHECKING", "type", "safety",
                    "summary", "⛔ 当前账号无审批权限，高危操作已拒绝: " + tool.get("name"), "detail", Map.of("tool", tool.get("name"), "status", "DENIED", "reason", "无变更工具执行权限（tool:exec:change），未进入审批队列")));
                return null;
            }
            long aid = db.insert(
                "insert into approval_orders(run_id,requester_id,title,risk_level,plan_json,rollback_plan,status,expires_at) values(?,?,?,?,?,?,?,?)",
                runId, userId, "高危运维动作审批", safetyCheck.getOrDefault("riskLevel","HIGH"),
                Jsons.toJson(Map.of("tool", tool.get("name"), "args", args)),
                "拒绝则跳过该工具，不影响其他诊断步骤", "PENDING",
                new java.sql.Timestamp(System.currentTimeMillis() + APPROVAL_TIMEOUT_SECONDS * 1000));
            CompletableFuture<String> waiter = new CompletableFuture<>();
            approvalWaiters.put(aid, waiter);
            String token;
            try {
                sse.emit(runId, "approval", sseEvent(state, "runId", runId, "approvalId", aid, "status", "PENDING"));
                sse.emit(runId, "evidence", sseEvent(state, "runId", runId, "step", "SAFETY_CHECKING", "type", "safety",
                    "summary", "⏳ 高危操作待审批: " + tool.get("name"), "detail", Map.of("approvalId", aid)));
                token = waiter.get(APPROVAL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } finally {
                approvalWaiters.remove(aid, waiter);
                if (!waiter.isDone()) {
                    db.update("update approval_orders set status=case when expires_at<=current_timestamp "
                        + "then 'EXPIRED' else 'CANCELLED' end, decided_at=current_timestamp "
                        + "where id=? and status='PENDING'", aid);
                }
            }
            sse.emit(runId, "evidence", sseEvent(state, "runId", runId, "step", "SAFETY_CHECKING", "type", "safety",
                "summary", token != null ? "✅ 高危操作已获审批，继续执行 " + tool.get("name")
                                    : "⛔ 高危操作未获审批/超时，已跳过 " + tool.get("name")));
            return token;
        } catch (InterruptedException ie) {
            // 恢复中断标志，让外层 ReAct 循环检测到取消并终止
            Thread.currentThread().interrupt();
            log.info("审批等待被中断 runId={}", runId);
            return null;
        } catch (Exception e) {
            log.warn("审批等待异常 runId={}: {}", runId, e.getMessage());
            return null;
        }
    }

    /** 查询指定用户是否具备指定权限码（无 SecurityContext 的异步/审批场景） */
    private boolean hasPerm(Long uid, String perm) {
        try {
            return db.opt("SELECT 1 FROM user_roles ur JOIN role_permissions rp ON ur.role_id=rp.role_id JOIN permissions p ON rp.permission_id=p.id WHERE ur.user_id=? AND p.perm_code=? LIMIT 1", uid, perm).isPresent();
        } catch (Exception e) {
            return false;
        }
    }

    /** 工具调用审计落库 tool_invocations（与普通模式对齐） */
    private void persistInvocation(ReactState state, Map<String,Object> tool, Map<String,Object> args, Map<String,Object> out) {
        try {
            db.update(
                "insert into tool_invocations(run_id,tool_id,node_id,args_json,stdout_hash,stderr_hash,exit_code,duration_ms,status) values(?,?,?,?,?,?,?,?,?)",
                state.runId, tool.get("id"), state.nodeId, Jsons.toJson(args),
                Hashing.sha256(String.valueOf(out.get("stdout"))), Hashing.sha256(String.valueOf(out.get("stderr"))),
                out.getOrDefault("exitCode", 0), out.getOrDefault("durationMs", 0), out.getOrDefault("status", "SUCCESS"));
        } catch (Exception e) {
            log.warn("工具调用落库失败 runId={} tool={}: {}", state.runId, tool.get("name"), e.getMessage());
        }
    }

    /** 截断长文本用于展示 */
    private static String truncate(String s, int max) {
        if (s == null || s.isEmpty()) return "";
        return s.length() > max ? s.substring(0, max) + "..." : s;
    }

    private Reflection observe(ReactState state, Observation observation) {
        Reflection reflection = new Reflection();
        reflection.iteration = state.iteration;
        reflection.observation = observation;

        if (!observation.success) {
            reflection.success = false;
            reflection.analysis = "工具执行失败: " + observation.message;
            reflection.suggestion = "尝试其他工具或请求人工帮助";
            reflection.needReplan = true;
            return reflection;
        }

        // FINISH/CLARIFY/ESCALATE 无需工具执行，LLM 已自行决策，直接信任
        if (observation.toolName == null || observation.toolName.isBlank()) {
            reflection.success = true;
            reflection.analysis = "智能体决策: " + observation.action;
            reflection.goalProgress = 1.0;
            return reflection;
        }

        String output = observation.output;
        // 宽松匹配：文件路径、大小、网络、状态等运维常见输出格式
        boolean hasUsefulInfo = output != null && !output.isBlank() && output.length() > 10 &&
                (output.contains("%") || output.contains("MB") || output.contains("KB") || output.contains("GB")
                        || output.contains("TB") || output.contains("kB") || output.contains("mB")
                        || output.contains("running") || output.contains("active")
                        || output.contains("error") || output.contains("success")
                        || output.contains("warning") || output.contains("failed")
                        || output.contains("/")       // 文件路径
                        || output.contains("\\")      // Windows 路径
                        || output.matches("(?s).*\\d+[KMGTP]\\b.*")   // 如 500M, 1.2G（大小后缀）
                        || output.contains("total") || output.contains("used")
                        || output.contains("available") || output.contains("free")
                        || output.contains("PID") || output.contains("cpu")
                        || output.contains("LISTEN") || output.contains("ESTABLISHED")
                        || output.contains("inode") || output.contains("docker")
                );

        if (!hasUsefulInfo) {
            reflection.success = false;
            reflection.analysis = "工具输出没有提供有用信息";
            reflection.suggestion = "尝试其他工具或调整参数";
            reflection.needReplan = true;
            return reflection;
        }

        String userPrompt = """
            你是运维诊断的质量评估专家。你的任务是分析工具执行结果是否对回答用户问题有价值，并评估当前的目标完成进度。

            ## 评估维度

            ### isUseful（是否有用）判断标准
            以下情况应判定为 **true**（有用）：
            - 输出包含具体的数值、路径、文件名、状态码等可操作信息
            - 输出虽为空但执行成功且确认了系统的某项状态（如：确认某服务正在运行）
            - 输出包含错误信息，但该错误信息本身就是有价值的诊断线索
            - 输出确认了某个诊断方向（如：磁盘使用率确实很高）

            以下情况应判定为 **false**（无用）：
            - 输出完全为空且没有确认任何状态
            - 输出是乱码、无法解析的内容
            - 输出与用户问题完全无关（如用户问磁盘，返回的是进程列表）
            - 工具执行失败（但失败原因本身如果提供了有用信息，仍可判 true）

            ### analysis（分析说明）
            简明扼要地说明：工具输出了什么关键信息？这些信息对解决用户问题有什么帮助？如果无用，说明为什么。

            ### suggestion（下一步建议）
            如果 isUseful=true：建议下一步应该怎么做（如：调用另一个工具验证、直接给出结论等）
            如果 isUseful=false：建议替代方案（如：换一个工具、调整参数、请求人工介入等）

            ### goalProgress（目标完成进度 0.0-1.0）
            基于已收集的证据，评估离完整回答用户问题还有多远：
            - 0.0-0.2: 刚开始，证据非常有限
            - 0.2-0.5: 收集了部分数据但差距还很大
            - 0.5-0.8: 收集了大部分关键数据，可以进行初步分析
            - 0.8-1.0: 证据充足，可以给出最终回答
            注意：不要因为一次工具执行就大幅跳跃，应渐进式评估。
            
            ## 用户问题
            {USER_INPUT}

            ## 执行的工具
            {TOOL_NAME}

            ## 工具输出
            {TOOL_OUTPUT}""";
        userPrompt = userPrompt
            .replace("{USER_INPUT}", state.userInput)
            .replace("{TOOL_NAME}", observation.toolName)
            .replace("{TOOL_OUTPUT}", output.length() > 2000 ? output.substring(0, 2000) : output);

        Map<String, Object> result = llm.chatForJson("", userPrompt);

        reflection.success = Boolean.TRUE.equals(result.get("isUseful"));
        reflection.analysis = String.valueOf(result.getOrDefault("analysis", "未分析"));
        reflection.suggestion = String.valueOf(result.getOrDefault("suggestion", ""));
        reflection.goalProgress = ((Number) result.getOrDefault("goalProgress", 0.0)).doubleValue();
        reflection.needReplan = !reflection.success;

        return reflection;
    }

    private Decision decide(ReactState state, Reflection reflection) {
        Decision decision = new Decision();

        // 【新增】人机协同：当LLM要求澄清时，生成澄清问题；同一子任务最多澄清一次
        if ("CLARIFY".equals(state.currentThought.action)
            && state.currentThought.clarifyQuestion != null
            && !state.currentThought.clarifyQuestion.isBlank()) {
            if (state.clarifyAsked) {
                // 已澄清过一次，不再重复打扰用户：用已有证据尽力回答
                decision.action = "FINISH";
                decision.finalAnswer = synthesizeAnswer(state);
                decision.reason = "已澄清过一次，基于现有证据尽力回答";
            } else {
                state.clarifyAsked = true;
                decision.action = "CLARIFY";
                decision.finalAnswer = state.currentThought.clarifyQuestion;
                decision.reason = "需要用户澄清";
            }
            return decision;
        }

        if (reflection.goalProgress >= 0.8) {
            String answer = synthesizeAnswer(state);
            decision.action = "FINISH";
            decision.finalAnswer = answer;
            decision.reason = "目标完成度 " + String.format("%.0f", reflection.goalProgress * 100) + "%";
            return decision;
        }

        if (reflection.needReplan || reflection.goalProgress == 0) {
            if (state.retries >= MAX_RETRIES) {
                decision.action = "ESCALATE";
                decision.finalAnswer = "多次尝试后仍无法获取有效信息，建议人工介入";
                decision.reason = "重试次数已达上限";
            } else {
                decision.action = "REPLAN";
                decision.reason = "当前路径无效，需要重新规划";
            }
            return decision;
        }

        if (state.observations.size() >= 5) {
            String answer = synthesizeAnswer(state);
            if (answer.length() > 100) {
                decision.action = "FINISH";
                decision.finalAnswer = answer;
                decision.reason = "已收集足够证据";
                return decision;
            }
        }

        decision.action = "CONTINUE";
        decision.reason = "继续收集信息";
        return decision;
    }

    private String synthesizeAnswer(ReactState state) {
        StringBuilder evidence = new StringBuilder();
        for (Observation obs : state.observations) {
            if (obs.success && obs.output != null && !obs.output.isBlank()) {
                evidence.append("【工具: ").append(obs.toolName).append("】\n");
                evidence.append(obs.output).append("\n\n");
            }
        }

        String ragContext = "";
        if (state.useKnowledge) {
            try {
                ragContext = ragService.retrieveAsContext(state.userInput, 5);
            } catch (Exception e) {
                log.warn("RAG检索失败: {}", e.getMessage());
            }
        }

        // 【新增】向量记忆检索上下文
        String vectorContext = "";
        try {
            vectorContext = vectorMemory.retrieveAsContext(state.userInput, 3);
        } catch (Exception e) {
            log.warn("向量记忆检索失败: {}", e.getMessage());
        }

        String memoryContext = "";
        try {
            var row = db.opt("SELECT memory_summary FROM agent_sessions WHERE id=?", state.sessionId);
            if (row.isPresent() && row.get().get("memory_summary") != null) {
                memoryContext = String.valueOf(row.get().get("memory_summary"));
            }
            String history = loadConversationHistory(state.sessionId, 6);
            if (!history.isBlank()) {
                memoryContext = (memoryContext.isBlank() ? "" : "【历史摘要】\n" + memoryContext + "\n\n") + "【本会话最近对话】\n" + history;
            }
        } catch (Exception ignored) {}

        String userPrompt = """
            你是 OS Agent 智能运维助手的最终报告生成模块。基于收集到的证据和知识库，给出专业、准确、可执行的运维诊断报告。

            ## 报告结构（必须按以下顺序组织）

            ### 1. 事实收集
            列出从工具执行中获取的关键指标和异常信号：
            - 使用具体的数值，不要模糊描述
            - 标注数据来源（来自哪个工具）
            - 如果有异常值，明确标注

            ### 2. 关联分析
            分析各指标之间的关联关系：
            - 找出关键指标的关联性（如：高CPU伴随高内存使用）
            - 定位问题的根本原因而非症状
            - 如果证据不足，明确说明"需要进一步排查的方向"
            
            ### 3. 风险评估
            评估当前状态的影响：
            - 🔴 高危：可能导致服务中断、数据丢失，需立即处理
            - 🟡 中危：影响性能或稳定性，建议在维护窗口处理
            - 🟢 低危：暂时不影响，可以持续观察
            
            ### 4. 方案建议
            给出具体可执行的运维建议：
            - 每个建议必须包含：具体命令或操作步骤、预期效果、回滚方案
            - 按优先级排列，最先执行最重要的
            - 如果某个建议有风险，必须明确标注警告
            
            ## 输出规范
            1. 使用 Markdown 格式，但不要过度使用标题层级（最多3级）
            2. 数值要精确，不要编造。如果工具输出没有该数值，如实写"未获取到"
            3. 如果使用了知识库参考资料，必须在文中相应位置用 [1] [2] 等编号标注
            4. 语气专业、简洁，避免过度修饰词
            5. 报告的结论必须有证据支撑，没有证据的推测要明确标注为"推测"
            
            ## 禁则
            - 禁止编造工具输出中不存在的数值
            - 禁止在没有证据的情况下断言"一切正常"
            - os.file.write 的 contentVerified=true 是回读逐字校验结果；UTF-8 字节数不等于字符数，禁止仅凭字节数判断内容错误
            - 文件名、路径和内容按原始 Unicode 文本比较，禁止擅自转换全角/半角标点
            - 禁止给出可能造成系统损害的不可逆操作建议（如 rm -rf）
            
            ## 输入信息
            
            ### 历史对话记忆
            {MEMORY_CONTEXT}
            
            ### 知识库参考
            {RAG_CONTEXT}
            
            ### 历史相似经验
            {VECTOR_CONTEXT}

            ### 用户问题
            {USER_INPUT}

            ### 收集到的证据
            {EVIDENCE}

            请生成专业的运维诊断报告。""";
        userPrompt = userPrompt
            .replace("{MEMORY_CONTEXT}", memoryContext)
            .replace("{RAG_CONTEXT}", ragContext)
            .replace("{VECTOR_CONTEXT}", vectorContext)
            .replace("{USER_INPUT}", state.userInput)
            .replace("{EVIDENCE}", evidence.toString());

        var answer = llm.chatStream("", userPrompt)
            .doOnNext(chunk -> sse.emit(state.runId, "chunk", sseEvent(state, "runId", state.runId, "text", chunk)))
            .collect(StringBuilder::new, StringBuilder::append)
            .map(StringBuilder::toString)
            .block();
        if (answer == null || answer.isBlank()) {
            return evidence.length() > 0
                ? "根据已收集的证据，系统分析如下：\n\n" + evidence.toString()
                : "已分析完成，但当前未收集到足够的系统诊断数据。";
        }
        return answer;
    }

    /** 加载本会话最近的历史对话（用户/助手消息），用于解决同一会话内"失忆"问题（memory_summary 未生成时兜底） */
    private String loadConversationHistory(Long sessionId, int limit) {
        if (sessionId == null || sessionId <= 0) return "";
        try {
            List<Map<String, Object>> rows = db.list(
                "select role, content from agent_messages where session_id=? and role in ('USER','ASSISTANT') order by id desc limit ?",
                sessionId, limit);
            if (rows.isEmpty()) return "";
            Collections.reverse(rows);
            StringBuilder sb = new StringBuilder();
            for (Map<String, Object> r : rows) {
                String role = "USER".equalsIgnoreCase(String.valueOf(r.get("role"))) ? "用户" : "助手";
                String content = String.valueOf(r.get("content"));
                if (content.isBlank()) continue;
                if (content.length() > 500) content = content.substring(0, 500) + "...(截断)";
                content = content.replace("\n", " ");
                sb.append("- ").append(role).append(": ").append(content).append("\n");
            }
            return sb.toString();
        } catch (Exception e) {
            log.warn("对话历史加载失败: {}", e.getMessage());
            return "";
        }
    }

    /** 幻觉检测：交叉验证LLM输出中的数值是否来自实际工具输出 */
    private String verifyAnswer(String rawAnswer, List<Observation> observations) {
        if (rawAnswer == null || rawAnswer.isBlank()) return "";
        List<String> factualData = new ArrayList<>();
        for (Observation obs : observations) {
            if (obs.success && obs.output != null && !obs.output.isBlank()) {
                factualData.add(obs.output);
            }
        }
        if (factualData.isEmpty()) return "";

        String checkPrompt = """
            你是事实核查助手。检查以下运维分析报告中的具体数值是否来自实际的工具输出。
            如果有编造的数值，指出问题。如果数据有根有据，回复空JSON。
            输出JSON: {"hallucinations":[{"claim":"声称的数值","evidence":"实际数据","severity":"CRITICAL|WARN"}]}
            
            工具输出:
            {TOOL_OUTPUTS}
            
            分析报告:
            {REPORT}""";
        checkPrompt = checkPrompt
            .replace("{TOOL_OUTPUTS}", String.join("\n---\n", factualData.stream()
                .map(s -> s.length() > 500 ? s.substring(0, 500) : s).toList()))
            .replace("{REPORT}", rawAnswer.length() > 1000 ? rawAnswer.substring(0, 1000) : rawAnswer);

        try {
            Map<String, Object> check = llm.chatForJson("", checkPrompt);
            Object hallucinations = check.get("hallucinations");
            if (hallucinations == null || (hallucinations instanceof List<?> l && l.isEmpty())) {
                return "";
            }
            return "\n\n---\n**事实核查警告**: LLM分析中可能存在未经验证的论述，请以工具实际输出为准。";
        } catch (Exception e) {
            return "";
        }
    }

    /** 构造 SSE 事件负载；多智能体子任务场景自动附带 taskId，前端据此按分支路由 */
    private Map<String, Object> sseEvent(ReactState state, Object... entries) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) {
            m.put(String.valueOf(entries[i]), entries[i + 1]);
        }
        if (state.subtaskId != null && !state.subtaskId.isBlank()) {
            m.put("taskId", state.subtaskId);
        }
        return m;
    }

    private List<String> extractTargets(String input) {
        List<String> targets = new ArrayList<>();
        String lower = input.toLowerCase();

        if (lower.contains("磁盘") || lower.contains("硬盘") || lower.contains("空间") || lower.contains("分区")) targets.add("disk");
        if (lower.contains("进程") || lower.contains("cpu") || lower.contains("负载") || lower.contains("僵尸")) targets.add("process");
        if (lower.contains("网络") || lower.contains("端口") || lower.contains("连接") || lower.contains("8080")) targets.add("network");
        if (lower.contains("服务") || lower.contains("nginx") || lower.contains("docker")) targets.add("service");
        if (lower.contains("日志") || lower.contains("journal") || lower.contains("异常")) targets.add("log");
        if (lower.contains("内存") || lower.contains("memory") || lower.contains("mem")) targets.add("memory");
        if (lower.contains("系统") || lower.contains("整体") || lower.contains("概览") || lower.contains("健康")) targets.add("system");

        return targets.isEmpty() ? List.of("system") : targets;
    }

    private static class ReactState {
        Long runId;
        Long sessionId;
        String userInput;
        Long nodeId;
        boolean useKnowledge;
        String subtaskId;
        boolean clarifyAsked;
        int iteration;
        String goal;
        String currentPlan;
        String traceId;
        Thought currentThought;
        Decision lastDecision;
        List<String> toolsUsed;
        List<Observation> observations;
        List<Reflection> reflectionHistory;
        List<String> errors;
        int retries;
        boolean isTerminated;
        /** 高危审批通过后的执行令牌（写操作需携带） */
        String approvalToken;
        /** 当前用户可调用的工具名集合（按账号权限过滤，null=不过滤） */
        java.util.Set<String> allowedTools;

        ReactState() {
            toolsUsed = new ArrayList<>();
            observations = new ArrayList<>();
            reflectionHistory = new ArrayList<>();
            errors = new ArrayList<>();
            retries = 0;
            isTerminated = false;
        }
    }

    private static class Thought {
        String action;
        String toolName;
        Map<String, Object> toolArgs;
        String reason;
        double confidence;
        String clarifyQuestion;
    }

    private static class Observation {
        int iteration;
        String action;
        String toolName;
        Map<String, Object> toolArgs;
        boolean success;
        String output;
        String error;
        long duration;
        String message;
    }

    private static class Reflection {
        int iteration;
        Observation observation;
        boolean success;
        String analysis;
        String suggestion;
        double goalProgress;
        boolean needReplan;
    }

    private static class Decision {
        String action;
        String finalAnswer;
        String reason;
    }

    public static class ExecutionResult {
        public Long runId;
        public Long sessionId;
        public boolean success;
        public String finalAnswer;
        public List<String> toolsUsed = new ArrayList<>();
        public int iterations;
        public boolean needsUserInput;
        /** 请求被安全策略阻断（用于前端展示 BLOCKED 状态） */
        public boolean blocked;
        /** ReAct 过程快照（steps/cards），用于历史回放与多智能体汇聚持久化 */
        public Map<String, Object> thinkingJson;
        public List<Map<String, Object>> citations = new ArrayList<>();
    }
}
