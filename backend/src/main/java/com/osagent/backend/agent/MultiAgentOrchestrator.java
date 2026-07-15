package com.osagent.backend.agent;

import com.osagent.backend.common.Jsons;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@Component
public class MultiAgentOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(MultiAgentOrchestrator.class);

    private final LlmGateway llm;
    private final AgentTrace trace;

    private static final int PARALLEL_THREADS = 5;
    private static final long TASK_TIMEOUT_SECONDS = 120;

    public MultiAgentOrchestrator(LlmGateway llm, AgentTrace trace) {
        this.llm = llm;
        this.trace = trace;
    }

    /**
     * 任务分解 + 并行执行 + 结果汇聚
     *
     * @param userInput 用户原始输入
     * @param context 上下文（可用节点、会话信息等）
     * @param executor 子任务执行函数式接口
     * @return 汇聚后的最终结果
     */
    public MultiAgentResult execute(String userInput, Map<String, Object> context,
                                     SubTaskExecutor executor) {
        log.info("MultiAgentOrchestrator 开始, userInput={}", userInput);

        // 1. LLM 任务分解
        List<SubTask> tasks = decompose(userInput, context);
        if (tasks.isEmpty()) {
            // 无法分解，fallback 为单任务
            log.info("任务不可分解，退化单任务执行");
            SubTask ss = new SubTask("main", userInput, "主任务", 1L);
            try {
                ReactExecutor.ExecutionResult r = executor.execute(ss.target, ss.nodeId);
                return new MultiAgentResult(true, r.finalAnswer, List.of(), 1);
            } catch (Exception e) {
                return new MultiAgentResult(false, "执行失败: " + e.getMessage(), List.of(), 1);
            }
        }

        log.info("任务分解完成: {}个子任务", tasks.size());

        // 2. 并行执行
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(tasks.size(), PARALLEL_THREADS));
        List<CompletableFuture<SubTaskResult>> futures = new ArrayList<>();

        for (SubTask task : tasks) {
            CompletableFuture<SubTaskResult> future = CompletableFuture.supplyAsync(() -> {
                try {
                    ReactExecutor.ExecutionResult r = executor.execute(task.target, task.nodeId);
                    return new SubTaskResult(task.id, task.label, r.success, r.finalAnswer);
                } catch (Exception e) {
                    return new SubTaskResult(task.id, task.label, false, "子任务异常: " + e.getMessage());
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
                results.add(new SubTaskResult("?", "超时任务", false, "超时: " + e.getMessage()));
            }
        }
        pool.shutdownNow();

        // 4. LLM 汇聚分析
        String finalAnswer = synthesize(userInput, results);

        return new MultiAgentResult(true, finalAnswer, results, tasks.size());
    }

    /** LLM 任务分解 */
    private List<SubTask> decompose(String userInput, Map<String, Object> context) {
        String prompt = """
            你是任务分解专家。把复杂运维任务拆成可独立并行执行的子任务。
            
            输出JSON数组，每个子任务步骤必须指定 targetObjects 和 nodeId:
            [{"id":"s1","label":"任务名称","description":"具体要做什么","target":"目标对象列表如disk,process,network","nodeId":1}]
            
            分解原则:
            - 每个子任务互不依赖，可并行执行
            - 目标对象使用标准分类: disk/process/network/service/log/memory/system
            - 如果任务简单无法分解，返回空数组 []
            - 只输出JSON，不要解释
            
            用户输入: %s
            上下文: %s""".formatted(userInput, Jsons.toJson(context));

        Map<String, Object> result = llm.chatForJson("", prompt);

        List<SubTask> tasks = new ArrayList<>();
        Object items = result.get("items");
        List<?> list = items instanceof List<?> l ? l :
                       result instanceof List<?> l2 ? l2 : List.of();

        for (Object item : list) {
            if (!(item instanceof Map<?, ?> m)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> row = (Map<String, Object>) m;
            String id = String.valueOf(row.getOrDefault("id", ""));
            String label = String.valueOf(row.getOrDefault("label", ""));
            String desc = String.valueOf(row.getOrDefault("description", ""));
            String target = String.valueOf(row.getOrDefault("target", "system"));
            long nodeId = ((Number) row.getOrDefault("nodeId", 1)).longValue();
            tasks.add(new SubTask(id, target, label + ": " + desc, nodeId));
        }

        return tasks;
    }

    /** LLM 结果汇聚 */
    private String synthesize(String userInput, List<SubTaskResult> results) {
        StringBuilder subResults = new StringBuilder();
        for (SubTaskResult r : results) {
            String answer = r.answer != null && r.answer.length() > 300
                ? r.answer.substring(0, 300) : (r.answer != null ? r.answer : "");
            subResults.append("- [").append(r.success ? "OK" : "FAIL")
                .append("] ").append(r.label).append(": ").append(answer).append("\n");
        }

        String prompt = """
            你是运维分析主管。综合各子智能体的诊断结果，给出统一报告。
            
            用户问题: %s
            
            子智能体结果:
            %s
            
            请给出综合诊断报告(Markdown)。""".formatted(userInput, subResults.toString());

        return llm.chat("", prompt);
    }

    private record SubTask(String id, String target, String label, long nodeId) {}

    private record SubTaskResult(String id, String label, boolean success, String answer) {}

    /** 子任务执行器函数式接口 */
    @FunctionalInterface
    public interface SubTaskExecutor {
        ReactExecutor.ExecutionResult execute(String userInput, Long nodeId);
    }

    public record MultiAgentResult(boolean success, String finalAnswer, List<?> subResults, int taskCount) {}
}
