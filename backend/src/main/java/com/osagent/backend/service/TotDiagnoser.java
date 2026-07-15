package com.osagent.backend.service;

import com.osagent.backend.agent.LlmGateway;
import com.osagent.backend.common.Jsons;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import java.util.*;

/**
 * Tree of Thought (ToT) 诊断器。
 * 对复杂运维问题生成多维诊断假设，评估最可能的分支，执行验证工具。
 */
@Service
public class TotDiagnoser {
    private static final Logger log = LoggerFactory.getLogger(TotDiagnoser.class);
    private final LlmGateway llm;
    private final ToolRegistryService registry;
    private final ToolSchema schema;

    public TotDiagnoser(LlmGateway llm, ToolRegistryService registry, ToolSchema schema) {
        this.llm = llm; this.registry = registry; this.schema = schema;
    }

    /**
     * 思维树推理：生成假设 → 评估 → 选择最优分支
     * @return { branches: [{hypothesis, likelihood, tools, reasoning}], selected: index }
     */
    public Map<String,Object> diagnose(String userInput, List<Map<String,Object>> initialEvidence) {
        log.info("ToT诊断开始: {}", userInput.substring(0, Math.min(50, userInput.length())));

        // Phase 1: 生成多维假设
        List<Map<String,Object>> hypotheses = generateHypotheses(userInput, initialEvidence);

        // Phase 2: 评估每条假设的可能性
        List<Map<String,Object>> evaluated = evaluateHypotheses(userInput, hypotheses, initialEvidence);

        // Phase 3: 选择最可能的假设
        int bestIdx = selectBest(evaluated);
        Map<String,Object> best = evaluated.get(bestIdx);

        // Phase 4: 为最佳假设推荐验证工具
        List<Map<String,Object>> verifyTools = recommendVerificationTools(userInput, best);

        log.info("ToT诊断完成: {}条假设, 最优={}, 验证工具={}个",
            hypotheses.size(), best.get("hypothesis"), verifyTools.size());

        return Map.of(
            "branches", evaluated,
            "selectedIdx", bestIdx,
            "bestHypothesis", best.get("hypothesis"),
            "confidence", best.getOrDefault("likelihood", "MEDIUM"),
            "verifyTools", verifyTools,
            "reasoning", best.getOrDefault("reasoning", "")
        );
    }

    /** Phase 1: LLM 生成 3-5 条诊断假设 */
    private List<Map<String,Object>> generateHypotheses(String input, List<Map<String,Object>> evidence) {
        try {
            String systemPrompt = """
              你是运维故障诊断专家。根据用户问题和已有证据，生成3-5条可能的诊断假设（思维树分支）。
              输出JSON数组：
              [{"hypothesis":"假设描述","likelihood":"HIGH|MEDIUM|LOW","reasoning":"推理依据","evidenceSignals":["信号1"]}]""";
            String userPrompt = "用户问题：" + input +
                (evidence.isEmpty() ? "" : "\n已有证据：" + Jsons.toJson(evidence)) +
                "\n请生成诊断假设";
            Map<String,Object> result = llm.chatForJson(systemPrompt, userPrompt);
            if (result.containsKey("error")) return fallbackHypotheses(input);
            // 处理不同返回格式: 直接数组 → {"items": [...]}, 或 {"branches": [...]}
            if (result.containsKey("items") && result.get("items") instanceof List<?> list) return castList(list);
            if (result.containsKey("branches") && result.get("branches") instanceof List<?> list) return castList(list);
            if (result instanceof List<?> list) return castList(list);
            return castList(List.of(result));
        } catch (Exception e) {
            log.warn("ToT假设生成失败: {}", e.getMessage());
            return fallbackHypotheses(input);
        }
    }

    /** Phase 2: 评估假设可能性 */
    private List<Map<String,Object>> evaluateHypotheses(String input, List<Map<String,Object>> hyps, List<Map<String,Object>> evidence) {
        try {
            String systemPrompt = """
              评估每条诊断假设的可能性（0.0-1.0），输出JSON：
              [{"hypothesis":"原假设","score":0.85,"evaluation":"评估依据","isBest":false}]""";
            String userPrompt = "用户问题：" + input + "\n假设列表：" + Jsons.toJson(hyps) +
                (evidence.isEmpty() ? "" : "\n已有证据：" + Jsons.toJson(evidence));
            Map<String,Object> result = llm.chatForJson(systemPrompt, userPrompt);
            if (result.containsKey("error")) return hyps;
            if (result.containsKey("items") && result.get("items") instanceof List<?> list) return mergeScores(hyps, castList(list));
            if (result.containsKey("evaluations") && result.get("evaluations") instanceof List<?> list) return mergeScores(hyps, castList(list));
            return hyps;
        } catch (Exception e) {
            log.warn("ToT评估失败: {}", e.getMessage());
            return hyps;
        }
    }

    /** Phase 3: 选 best */
    private int selectBest(List<Map<String,Object>> evaluated) {
        double bestScore = 0; int bestIdx = 0;
        for (int i = 0; i < evaluated.size(); i++) {
            Map<String,Object> h = evaluated.get(i);
            double score = parseScore(h);
            String likelihood = String.valueOf(h.getOrDefault("likelihood", "MEDIUM"));
            if ("HIGH".equalsIgnoreCase(likelihood)) score += 0.3;
            if (score > bestScore) { bestScore = score; bestIdx = i; }
        }
        return bestIdx;
    }

    /** Phase 4: 推荐验证工具 */
    private List<Map<String,Object>> recommendVerificationTools(String input, Map<String,Object> hypothesis) {
        try {
            List<Map<String,Object>> tools = registry.list(true);
            String toolList = schema.buildToolPrompt(tools);
            String systemPrompt = """
              为以下诊断假设推荐验证工具。输出JSON：
              [{"tool":"os.disk.usage","args":{},"reason":"为什么选这个工具","priority":1}]""";
            String userPrompt = "用户问题：" + input + "\n诊断假设：" + Jsons.toJson(hypothesis) + "\n" + toolList;
            Map<String,Object> result = llm.chatForJson(systemPrompt, userPrompt);
            if (result.containsKey("error")) return List.of();
            if (result.containsKey("items") && result.get("items") instanceof List<?> l) return castList(l);
            if (result.containsKey("tools") && result.get("tools") instanceof List<?> l) return castList(l);
            if (result instanceof List<?> l) return castList(l);
            return List.of();
        } catch (Exception e) { return List.of(); }
    }

    private double parseScore(Map<String,Object> h) {
        try { return Double.parseDouble(String.valueOf(h.getOrDefault("score", "0.5"))); }
        catch (Exception e) { return 0.5; }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String,Object>> castList(List<?> list) {
        List<Map<String,Object>> result = new ArrayList<>();
        for (Object o : list) {
            if (o instanceof Map<?,?> m) result.add(new LinkedHashMap<>((Map<String,Object>) m));
        }
        return result;
    }

    private List<Map<String,Object>> mergeScores(List<Map<String,Object>> hyps, List<Map<String,Object>> evals) {
        for (int i = 0; i < Math.min(hyps.size(), evals.size()); i++) {
            Map<String,Object> e = evals.get(i);
            hyps.get(i).put("score", e.getOrDefault("score", "0.5"));
            hyps.get(i).put("evaluation", e.getOrDefault("evaluation", ""));
        }
        return hyps;
    }

    private List<Map<String,Object>> fallbackHypotheses(String input) {
        return List.of(
            Map.of("hypothesis","磁盘空间不足","likelihood","HIGH","reasoning","最常见原因","evidenceSignals",List.of("disk usage > 80%")),
            Map.of("hypothesis","进程异常","likelihood","MEDIUM","reasoning","可能僵尸进程或CPU占用","evidenceSignals",List.of("zombie process")),
            Map.of("hypothesis","日志积累","likelihood","MEDIUM","reasoning","日志文件过大导致磁盘满","evidenceSignals",List.of("large log files")),
            Map.of("hypothesis","服务异常","likelihood","LOW","reasoning","服务crash或配置错误","evidenceSignals",List.of("service down"))
        );
    }
}
