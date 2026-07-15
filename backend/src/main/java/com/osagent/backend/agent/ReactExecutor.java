package com.osagent.backend.agent;

import com.osagent.backend.db.Db;
import com.osagent.backend.common.Jsons;
import com.osagent.backend.service.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.*;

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

    public ReactExecutor(Db db, LlmGateway llm, ToolRegistryService toolRegistry,
                        ExecutorClient executorClient, LongTermMemory memory,
                        SafetyGatewayService safetyService, RagService ragService,
                        VectorMemory vectorMemory, AgentTrace trace) {
        this.db = db;
        this.llm = llm;
        this.toolRegistry = toolRegistry;
        this.executorClient = executorClient;
        this.memory = memory;
        this.safetyService = safetyService;
        this.ragService = ragService;
        this.vectorMemory = vectorMemory;
        this.trace = trace;
    }

    public ExecutionResult execute(Long runId, Long sessionId, String userInput, Long nodeId) {
        log.info("ReActExecutor 开始执行 runId={} sessionId={}", runId, sessionId);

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
        state.iteration = 0;
        state.goal = userInput;
        state.toolsUsed = new ArrayList<>();
        state.observations = new ArrayList<>();
        state.reflectionHistory = new ArrayList<>();
        state.traceId = traceId;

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
                Thought thought = reason(state);
                state.currentThought = thought;
                // 【新增】记录推理步骤
                trace.recordReason(traceId, state.iteration, thought.action, thought.toolName, thought.reason, thought.confidence);
                log.info("推理结果: action={} reason={}", thought.action, thought.reason);

                Observation observation = act(state, thought);
                state.observations.add(observation);
                // 【新增】记录行动步骤
                trace.recordAct(traceId, state.iteration, observation.toolName, observation.success, observation.duration, observation.message);

                Reflection reflection = observe(state, observation);
                state.reflectionHistory.add(reflection);
                // 【新增】记录观察步骤
                trace.recordObserve(traceId, state.iteration, reflection.success, reflection.goalProgress, reflection.analysis);

                Decision decision = decide(state, reflection);
                state.lastDecision = decision;
                // 【新增】记录决策步骤
                trace.recordDecide(traceId, state.iteration, decision.action, decision.reason);

                switch (decision.action) {
                    case "CONTINUE" -> { continue; }
                    case "FINISH" -> {
                        state.isTerminated = true;
                        result.success = true;
                        String verifiedAnswer = decision.finalAnswer;
                        try {
                            String warning = verifyAnswer(verifiedAnswer, state.observations);
                            if (!warning.isBlank()) verifiedAnswer += warning;
                        } catch (Exception e) { log.warn("幻觉检测失败: {}", e.getMessage()); }
                        result.finalAnswer = verifiedAnswer;
                        // 提取 RAG 引用元数据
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
                        state.retries = 0;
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

        String toolList = Jsons.toJson(toolRegistry.list(true));

        String userPrompt = """
            你是智能运维助手，执行ReAct推理。分析状态决定下一步行动。
            
            输出JSON:
            {
              "action": "USE_TOOL|FINISH|CLARIFY|ESCALATE",
              "toolName": "工具名或空",
              "toolArgs": {} 或 null,
              "reason": "决策理由",
              "confidence": 0.0-1.0,
              "clarifyQuestion": "向用户提问的内容(action为CLARIFY时填写)"
            }
            
            规则:
            - USE_TOOL: 需要获取更多信息时调用工具
            - FINISH: 已有足够信息回答用户
            - CLARIFY: 用户意图模糊，需要向用户提问澄清(生成clarifyQuestion)
            - ESCALATE: 无法处理的极端情况
            
            当前状态:
            - 用户问题: %s
            - 已执行工具: %s
            - 已收集证据: %d条
            - 历史成功模式: %d个
            
            可用工具: %s
            
            请输出JSON。""".formatted(
                state.userInput,
                Jsons.toJson(state.toolsUsed),
                state.observations.size(),
                similarPatterns.size(),
                toolList
        );

        Map<String, Object> result = llm.chatForJson("", userPrompt);

        Thought thought = new Thought();
        thought.action = String.valueOf(result.getOrDefault("action", "USE_TOOL"));
        thought.toolName = String.valueOf(result.getOrDefault("toolName", ""));
        thought.toolArgs = (Map<String, Object>) result.getOrDefault("toolArgs", Map.of());
        thought.reason = String.valueOf(result.getOrDefault("reason", "未提供理由"));
        thought.confidence = ((Number) result.getOrDefault("confidence", 0.7)).doubleValue();
        thought.clarifyQuestion = String.valueOf(result.getOrDefault("clarifyQuestion", ""));

        if (!similarPatterns.isEmpty() && similarPatterns.get(0).successRate() > 0.7) {
            List<String> recommendedTools = memory.recommendTools("QUERY", targets);
            if (!recommendedTools.isEmpty() && thought.action.equals("USE_TOOL")) {
                String bestTool = recommendedTools.get(0);
                if (!state.toolsUsed.contains(bestTool)) {
                    thought.toolName = bestTool;
                    thought.reason = "历史模式推荐: " + thought.reason;
                    thought.confidence = Math.min(1.0, thought.confidence + 0.2);
                }
            }
        }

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

                Map<String, Object> safetyCheck = safetyService.validateToolCall(
                        state.runId, tool, args);
                if ("BLOCK".equals(safetyCheck.get("decision"))) {
                    observation.success = false;
                    observation.message = "工具调用被安全策略阻断: " + safetyCheck.get("matchedPolicies");
                    return observation;
                }

                log.info("执行工具: {} args={}", toolName, args);
                Map<String, Object> result = executorClient.execute(
                        state.runId, state.nodeId, toolName, args, null);

                observation.toolName = toolName;
                observation.toolArgs = args;
                observation.success = "SUCCESS".equals(result.get("status"));
                observation.output = String.valueOf(result.getOrDefault("stdout", ""));
                observation.error = String.valueOf(result.getOrDefault("stderr", ""));
                observation.duration = ((Number) result.getOrDefault("durationMs", 0)).longValue();
                observation.message = observation.success ? "执行成功" : "执行失败";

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

        String output = observation.output;
        boolean hasUsefulInfo = output != null && !output.isBlank() &&
                (output.contains("%") || output.contains("MB") || output.contains("KB") ||
                        output.contains("running") || output.contains("active") ||
                        output.contains("error") || output.contains("success") ||
                        output.contains("warning") || output.contains("failed"));

        if (!hasUsefulInfo) {
            reflection.success = false;
            reflection.analysis = "工具输出没有提供有用信息";
            reflection.suggestion = "尝试其他工具或调整参数";
            reflection.needReplan = true;
            return reflection;
        }

        String userPrompt = """
            分析工具执行结果是否有助于回答用户问题。
            
            输出JSON:
            {
              "analysis": "分析说明",
              "isUseful": true/false,
              "suggestion": "下一步建议",
              "goalProgress": 0.0-1.0
            }
            
            用户问题: %s
            工具: %s
            输出: %s""".formatted(
                state.userInput,
                observation.toolName,
                output.length() > 2000 ? output.substring(0, 2000) : output
        );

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

        // 【新增】人机协同：当LLM要求澄清时，生成澄清问题
        if ("CLARIFY".equals(state.currentThought.action)
            && state.currentThought.clarifyQuestion != null
            && !state.currentThought.clarifyQuestion.isBlank()) {
            decision.action = "CLARIFY";
            decision.finalAnswer = state.currentThought.clarifyQuestion;
            decision.reason = "需要用户澄清";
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
        try {
            ragContext = ragService.retrieveAsContext(state.userInput, 3);
        } catch (Exception e) {
            log.warn("RAG检索失败: {}", e.getMessage());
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
        } catch (Exception ignored) {}

        String userPrompt = """
            你是OS Agent智能运维助手。根据收集到的证据和知识库回答用户问题。
            
            思维链分析:
            1. 事实收集：梳理采集到的系统数据中的关键指标和异常信号
            2. 关联分析：分析各指标间的关联关系，定位问题根因
            3. 风险评估：评估当前状态对系统稳定性的影响程度
            4. 方案建议：给出具体、可执行的运维建议
            
            引用要求：如果使用了知识库参考资料，必须在回答中用 [1] [2] 等编号标注引用来源。
            
            历史对话记忆:
            %s
            
            知识库参考:
            %s
            
            历史相似经验:
            %s
            
            用户问题:
            %s
            
            收集到的证据:
            %s
            
            请给出详细的诊断报告。""".formatted(
                memoryContext,
                ragContext,
                vectorContext,
                state.userInput,
                evidence.toString()
        );

        return llm.chat("", userPrompt);
    }

    /** 幻觉检测：交叉验证LLM输出中的数值是否来自实际工具输出 */
    private String verifyAnswer(String rawAnswer, List<Observation> observations) {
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
            %s
            
            分析报告:
            %s""".formatted(
                String.join("\n---\n", factualData.stream()
                    .map(s -> s.length() > 500 ? s.substring(0, 500) : s).toList()),
                rawAnswer.length() > 1000 ? rawAnswer.substring(0, 1000) : rawAnswer
        );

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
        public List<Map<String, Object>> citations = new ArrayList<>();
    }
}