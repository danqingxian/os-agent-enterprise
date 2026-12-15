package com.osagent.backend.agent;

import com.osagent.backend.common.Jsons;
import com.osagent.backend.service.SseHub;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class MultiAgentOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(MultiAgentOrchestrator.class);

    private final LlmGateway llm;
    private final AgentTrace trace;
    private final SseHub sse;

    private static final int PARALLEL_THREADS = 5;
    /** 子任务最大等待时间：需覆盖高危审批等待（与 APPROVAL_TIMEOUT_SECONDS 对齐） */
    private static final long TASK_TIMEOUT_SECONDS = 1800;
    /** 用户澄清等待超时（秒） */
    private static final long CLARIFY_TIMEOUT_SECONDS = 180;

    /** 挂起的澄清请求: runId -> future(用户提交的回答) */
    private final ConcurrentHashMap<Long, CompletableFuture<Map<String, String>>> clarifyWaiters = new ConcurrentHashMap<>();

    /** 用户提交澄清回答，唤醒挂起的多智能体流程 */
    public void resolveClarify(Long runId, Map<String, String> answers) {
        CompletableFuture<Map<String, String>> f = clarifyWaiters.get(runId);
        if (f != null) {
            f.complete(answers != null ? answers : Map.of());
            log.info("澄清已提交 runId={} answers={}", runId, answers);
        } else {
            log.warn("澄清提交时无挂起请求 runId={}", runId);
        }
    }

    /** 子任务输入 = 任务描述 + 原始用户需求，让子智能体明确要做什么，避免无谓澄清 */
    private String buildSubTaskInput(String userInput, SubTask task) {
        return task.label() + "\n\n【原始用户需求】" + userInput;
    }

    public MultiAgentOrchestrator(LlmGateway llm, AgentTrace trace, SseHub sse) {
        this.llm = llm;
        this.trace = trace;
        this.sse = sse;
    }

    /**
     * 任务分解 + 并行执行 + 结果汇聚
     *
     * @param userInput 用户原始输入
     * @param context 上下文（可用节点、会话信息等）
     * @param executor 子任务执行函数式接口
     * @return 汇聚后的最终结果
     */
    public MultiAgentResult execute(Long runId, String userInput, Map<String, Object> context,
                                     SubTaskExecutor executor) {
        log.info("MultiAgentOrchestrator 开始, runId={} userInput={}", runId, userInput);

        // 1. LLM 任务分解
        List<SubTask> tasks = decompose(userInput, context);
        if (tasks.isEmpty()) {
            // 无法分解，fallback 为单任务
            log.info("任务不可分解，退化单任务执行");
            SubTask ss = new SubTask("main", userInput, "主任务", 1L);
            sse.emit(runId, "subtask_start", Map.of("runId", runId, "taskId", ss.id, "label", ss.label, "agentType", "main"));
            try {
                ReactExecutor.ExecutionResult r = executor.execute(ss.id, ss.target, ss.nodeId);
                sse.emit(runId, "subtask_complete", Map.of("runId", runId, "taskId", ss.id, "success", r.success, "result", r.finalAnswer));
                List<Object> tjSteps = r.thinkingJson != null ? (List<Object>) r.thinkingJson.getOrDefault("steps", List.of()) : List.of();
                List<Object> tjCards = r.thinkingJson != null ? (List<Object>) r.thinkingJson.getOrDefault("cards", List.of()) : List.of();
                Map<String, Object> thinking = Map.of(
                    "steps", tjSteps, "cards", tjCards,
                    "subTasks", List.of(Map.of(
                        "taskId", ss.id, "label", ss.label, "status", r.success ? "completed" : "failed",
                        "result", r.finalAnswer, "thinkingSteps", tjSteps, "evidenceCards", tjCards)));
                return new MultiAgentResult(true, r.finalAnswer, List.of(), 1, thinking);
            } catch (Exception e) {
                sse.emit(runId, "subtask_complete", Map.of("runId", runId, "taskId", ss.id, "success", false, "result", e.getMessage()));
                return new MultiAgentResult(false, "执行失败: " + e.getMessage(), List.of(), 1,
                    Map.of("steps", List.of(), "cards", List.of(), "subTasks", List.of()));
            }
        }

        log.info("任务分解完成: {}个子任务", tasks.size());

        // 2. 并行执行
        Map<String, SubTask> taskMap = new HashMap<>();
        for (SubTask task : tasks) taskMap.put(task.id(), task);

        ExecutorService pool = Executors.newFixedThreadPool(Math.min(tasks.size(), PARALLEL_THREADS));
        List<CompletableFuture<SubTaskResult>> futures = new ArrayList<>();

        for (SubTask task : tasks) {
            // SSE: 通知前端子任务开始
            sse.emit(runId, "subtask_start", Map.of("runId", runId, "taskId", task.id(), "label", task.label(), "agentType", task.target()));
            CompletableFuture<SubTaskResult> future = CompletableFuture.supplyAsync(() -> {
                try {
                    ReactExecutor.ExecutionResult r = executor.execute(task.id(), buildSubTaskInput(userInput, task), task.nodeId());
                    SubTaskResult sr = new SubTaskResult(task.id(), task.label(), r.success, r.finalAnswer, r.needsUserInput, r.thinkingJson);
                    // SSE: 通知前端子任务完成
                    sse.emit(runId, "subtask_complete", Map.of("runId", runId, "taskId", task.id(), "success", r.success, "result", r.finalAnswer));
                    return sr;
                } catch (Exception e) {
                    SubTaskResult sr = new SubTaskResult(task.id(), task.label(), false, "子任务异常: " + e.getMessage(), false, null);
                    sse.emit(runId, "subtask_complete", Map.of("runId", runId, "taskId", task.id(), "success", false, "result", e.getMessage()));
                    return sr;
                }
            }, pool);
            futures.add(future);
        }

        // 3. 等待所有子任务完成
        List<SubTaskResult> results = new ArrayList<>();
        for (CompletableFuture<SubTaskResult> f : futures) {
            try {
                results.add(f.get(TASK_TIMEOUT_SECONDS, TimeUnit.SECONDS));
            } catch (Exception e) {
                results.add(new SubTaskResult("?", "超时任务", false, "超时: " + e.getMessage(), false, null));
            }
        }
        pool.shutdownNow();

        // 4. 聚合澄清：一次表单收集所有需要用户确认的子任务，提交后重新执行
        List<SubTaskResult> needClarify = results.stream().filter(SubTaskResult::needClarify).toList();
        if (!needClarify.isEmpty()) {
            log.info("{} 个子任务需要用户澄清, runId={}", needClarify.size(), runId);
            List<Map<String, Object>> questions = new ArrayList<>();
            for (SubTaskResult r : needClarify) {
                Map<String, Object> q = new LinkedHashMap<>();
                q.put("taskId", r.id());
                q.put("label", r.label());
                q.put("question", r.answer().replace("【需要确认】", "").trim());
                questions.add(q);
            }
            sse.emit(runId, "clarify", Map.of("runId", runId, "questions", questions));

            CompletableFuture<Map<String, String>> waiter = new CompletableFuture<>();
            clarifyWaiters.put(runId, waiter);
            Map<String, String> answers;
            try {
                answers = waiter.get(CLARIFY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (Exception e) {
                log.warn("澄清等待超时/中断 runId={}: {}", runId, e.getMessage());
                answers = Map.of();
            } finally {
                clarifyWaiters.remove(runId);
            }

            // 用用户回答重新执行需要澄清的子任务
            for (SubTaskResult r : needClarify) {
                String answer = answers.get(r.id());
                if (answer == null || answer.isBlank()) continue;
                SubTask task = taskMap.get(r.id());
                if (task == null) continue;
                try {
                    ReactExecutor.ExecutionResult rr = executor.execute(task.id(),
                        buildSubTaskInput(userInput, task) + "\n【用户补充】" + answer, task.nodeId());
                    sse.emit(runId, "subtask_complete", Map.of("runId", runId, "taskId", task.id(),
                        "success", rr.success, "result", rr.finalAnswer));
                    for (int i = 0; i < results.size(); i++) {
                        if (results.get(i).id().equals(task.id())) {
                            results.set(i, new SubTaskResult(task.id(), task.label(), rr.success, rr.finalAnswer, false, rr.thinkingJson));
                            break;
                        }
                    }
                } catch (Exception e) {
                    log.warn("澄清后重新执行失败 taskId={}: {}", task.id(), e.getMessage());
                }
            }
        }

        // 5. LLM 汇聚分析
        String finalAnswer = synthesize(runId, userInput, results);

        // 6. 组装并行树快照（主流程 steps + 各分支 ReAct 详情），供持久化到聊天窗口
        List<Map<String, Object>> subTasksView = new ArrayList<>();
        for (SubTaskResult r : results) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("taskId", r.id());
            view.put("label", r.label());
            view.put("status", r.success() ? "completed" : "failed");
            view.put("result", r.answer());
            Map<String, Object> tj = r.thinkingJson();
            view.put("thinkingSteps", tj != null ? tj.getOrDefault("steps", List.of()) : List.of());
            view.put("evidenceCards", tj != null ? tj.getOrDefault("cards", List.of()) : List.of());
            subTasksView.add(view);
        }
        Map<String, Object> thinking = Map.of(
            "steps", List.of(
                Map.of("key", "DECOMPOSE", "label", "任务分解", "status", "done"),
                Map.of("key", "PARALLEL", "label", "并行执行 " + tasks.size() + " 个分支", "status", "done"),
                Map.of("key", "SYNTHESIZE", "label", "结果汇聚", "status", "done")),
            "cards", List.of(),
            "subTasks", subTasksView);

        return new MultiAgentResult(true, finalAnswer, results, tasks.size(), thinking);
    }

    /** LLM 任务分解 */
    private List<SubTask> decompose(String userInput, Map<String, Object> context) {
        String prompt = """
            你是任务分解专家。把用户的运维请求拆成可独立并行执行的子任务。

            输出JSON数组（不要用markdown代码块包裹），每个元素格式:
            [{"id":"s1","label":"磁盘检查","description":"检查磁盘使用率和占用大户","target":"disk"}]

            分解原则:
            - 每个子任务互不依赖、可并行执行，通常拆成 2-4 个
            - target 使用标准分类之一: disk/process/network/service/log/memory/system
            - 简单请求可返回 1-2 个，但尽量从不同维度拆分以便并行
            - 只输出JSON数组，不要额外解释

            用户输入: {USER_INPUT}
            上下文: {CONTEXT}"""
            .replace("{USER_INPUT}", userInput)
            .replace("{CONTEXT}", Jsons.toJson(context));

        Map<String, Object> result = llm.chatForJson("", prompt);

        // 兼容多种包装结构: 顶层数组 / {"items":[...]} / {"tasks":[...]} / {"subTasks":[...]} / {"subtasks":[...]} / {"task_list":[...]}
        Object items = result.get("items");
        if (!(items instanceof List<?>)) items = result.get("tasks");
        if (!(items instanceof List<?>)) items = result.get("subTasks");
        if (!(items instanceof List<?>)) items = result.get("subtasks");
        if (!(items instanceof List<?>)) items = result.get("task_list");
        List<?> list = items instanceof List<?> l ? l : List.of();

        // 正则兜底：chatForJson 解析失败时，从原始文本提取第一个 JSON 数组
        if (list.isEmpty() && result.get("raw") != null) {
            Matcher m = Pattern.compile("\\[\\s*\\{.*?\\}\\s*\\]", Pattern.DOTALL).matcher(String.valueOf(result.get("raw")));
            if (m.find()) {
                try {
                    List<Map<String, Object>> parsed = Jsons.list(m.group());
                    if (!parsed.isEmpty()) list = parsed;
                } catch (Exception ignored) {}
            }
        }

        // 子任务统一使用真实 nodeId，不信任 LLM 编造的 nodeId
        long nodeId = context.get("nodeId") instanceof Number n ? n.longValue() : 1L;
        List<SubTask> tasks = new ArrayList<>();
        int idx = 0;
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> m)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> row = (Map<String, Object>) m;
            String id = String.valueOf(row.getOrDefault("id", ""));
            if (id.isBlank()) id = "s" + (idx + 1);
            String label = String.valueOf(row.getOrDefault("label", "任务" + (idx + 1)));
            String desc = String.valueOf(row.getOrDefault("description", ""));
            String target = String.valueOf(row.getOrDefault("target", "system"));
            if (target.isBlank()) target = "system";
            tasks.add(new SubTask(id, target, label + ": " + desc, nodeId));
            idx++;
        }

        if (tasks.isEmpty()) {
            log.warn("LLM 任务分解失败，改用启发式规则分解");
            return decomposeFallback(userInput, nodeId);
        }
        log.info("任务分解完成: {} 个子任务", tasks.size());
        return tasks;
    }

    /** 启发式兜底分解：LLM 不可用时，按用户输入命中维度拆出并行子任务 */
    private List<SubTask> decomposeFallback(String userInput, long nodeId) {
        String lower = userInput.toLowerCase();
        List<String> dims = new ArrayList<>();
        if (lower.contains("磁盘") || lower.contains("硬盘") || lower.contains("空间") || lower.contains("分区")) dims.add("disk");
        if (lower.contains("进程") || lower.contains("cpu") || lower.contains("负载") || lower.contains("僵尸")) dims.add("process");
        if (lower.contains("网络") || lower.contains("端口") || lower.contains("连接")) dims.add("network");
        if (lower.contains("服务") || lower.contains("nginx") || lower.contains("docker")) dims.add("service");
        if (lower.contains("日志") || lower.contains("异常") || lower.contains("journal")) dims.add("log");
        if (lower.contains("内存") || lower.contains("memory") || lower.contains("mem")) dims.add("memory");
        if (dims.isEmpty()) dims.add("system");
        // 只命中一个维度时补充 system 概览，保证至少两个并行分支
        if (dims.size() == 1 && !"system".equals(dims.get(0))) dims.add("system");

        Map<String, String> labels = Map.of(
                "disk", "磁盘状态检查",
                "process", "进程与CPU检查",
                "network", "网络与端口检查",
                "service", "服务状态检查",
                "log", "日志异常分析",
                "memory", "内存状态检查",
                "system", "系统整体概览");
        List<SubTask> tasks = new ArrayList<>();
        int i = 0;
        for (String d : dims) {
            i++;
            tasks.add(new SubTask("s" + i, d,
                    labels.getOrDefault(d, d) + ": 针对「" + d + "」维度的并行诊断", nodeId));
        }
        log.info("启发式兜底分解: {} 个子任务", tasks.size());
        return tasks;
    }

    /** LLM 结果汇聚（总结代理：只提炼各子智能体结论，不复述原始输出） */
    private String synthesize(Long runId, String userInput, List<SubTaskResult> results) {
        StringBuilder subResults = new StringBuilder();
        for (SubTaskResult r : results) {
            String answer = r.answer != null && r.answer.length() > 1500
                ? r.answer.substring(0, 1500) : (r.answer != null ? r.answer : "");
            subResults.append("- [").append(r.success ? "OK" : "FAIL")
                .append("] ").append(r.label).append(": ").append(answer).append("\n");
        }

        String prompt = """
            你是多智能体系统的总结代理(Summarizer Agent)。多个子智能体已分别完成诊断，请你汇总成一份精炼的统一报告。

            写作要求：
            1. 以总结视角输出，不要复述子智能体的原始输出、完整数据表格或冗长的工具命令清单
            2. 每个检查维度只用 1-3 句话给出核心结论（健康/异常 + 关键指标 + 风险等级）
            3. 开头给出总体结论（系统正常 / 存在 N 项风险），结尾给出优先级行动清单（P0/P1/P2 + 一句话说明）
            4. 对失败或未完成的维度，一句话说明原因即可，不要展开
            5. 使用 Markdown，全文控制在 600 字以内

            用户问题: {USER_INPUT}

            子智能体结果:
            {SUB_RESULTS}"""
            .replace("{USER_INPUT}", userInput)
            .replace("{SUB_RESULTS}", subResults.toString());

        StringBuilder full = new StringBuilder();
        String answer = llm.chatStream("", prompt)
            .doOnNext(chunk -> {
                sse.emit(runId, "chunk", Map.of("runId", runId, "text", chunk));
                full.append(chunk);
            })
            .collect(StringBuilder::new, StringBuilder::append)
            .map(StringBuilder::toString)
            .block();
        return answer != null && !answer.isBlank() ? answer : full.toString();
    }

    private record SubTask(String id, String target, String label, long nodeId) {}

    private record SubTaskResult(String id, String label, boolean success, String answer, boolean needClarify,
                                 Map<String, Object> thinkingJson) {}

    /** 子任务执行器函数式接口 */
    @FunctionalInterface
    public interface SubTaskExecutor {
        ReactExecutor.ExecutionResult execute(String taskId, String userInput, Long nodeId);
    }

    public record MultiAgentResult(boolean success, String finalAnswer, List<?> subResults, int taskCount,
                                   Map<String, Object> thinking) {}
}
