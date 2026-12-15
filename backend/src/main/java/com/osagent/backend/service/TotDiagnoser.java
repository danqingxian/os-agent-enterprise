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
              你是资深运维故障诊断专家，擅长使用"思维树"(Tree of Thought)方法进行系统性问题排查。

              ## 你的任务
              根据用户问题描述和已有的诊断证据，生成 3-5 条可能的诊断假设。每条假设代表一条值得验证的诊断路径（思维树的一个分支）。

              ## 假设质量要求
              1. **具体性**: 假设必须具体，明确指向某个系统组件或指标异常（不要写"可能是系统问题"这种泛泛之谈）
              2. **可验证性**: 每条假设必须能被具体的工具调用验证（如：磁盘假设→用 os.disk.usage 验证）
              3. **差异性**: 不同假设应覆盖不同的根因方向，避免重复
              4. **层次性**: 从表到里排列，先写最可能的表层原因，再写深层根因

              ## likelihood 评分指南
              - HIGH: 该假设与用户描述的症状高度吻合，是大概率原因
              - MEDIUM: 有一定可能性，需要验证
              - LOW: 可能性较低但值得排除

              ## evidenceSignals 信号
              列出支持该假设的已有信号或需要确认的信号，每条信号应简短明确。

              ## 常见运维假设模式参考
              - 磁盘问题: 空间不足、inode耗尽、IO瓶颈、大文件堆积
              - 进程问题: CPU飙升、内存泄漏、僵尸进程、进程崩溃
              - 网络问题: 端口占用、连接超时、防火墙阻断、DNS失败
              - 服务问题: 配置错误、依赖缺失、版本不兼容、资源限制
              - 内存问题: OOM Killer、swap颠簸、缓存溢出

              ## 输出格式（严格JSON数组）
              [{"hypothesis":"假设描述","likelihood":"HIGH|MEDIUM|LOW","reasoning":"为什么这个假设合理","evidenceSignals":["信号1","信号2"]}]

              不要输出markdown代码块标记，只输出纯JSON数组。""";
            String userPrompt = "## 用户问题\n" + input +
                (evidence.isEmpty() ? "\n\n## 提示：目前无已有证据，请根据用户描述的症状生成初始假设列表" :
                 "\n\n## 已有证据\n" + Jsons.toJson(evidence)) +
                "\n\n请生成诊断假设";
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
              你是运维故障诊断专家，负责评估诊断假设的可能性并协助选择最佳验证路径。

              ## 你的任务
              基于用户问题和已有证据，对每条诊断假设打分（0.0-1.0），并标记最可能的假设。

              ## score 评分指南
              - 0.9-1.0: 高度匹配，已有证据强烈支持该假设
              - 0.7-0.9: 比较匹配，逻辑与证据基本一致
              - 0.5-0.7: 可能匹配，有一定合理性但缺乏关键证据
              - 0.3-0.5: 不太匹配，与已知事实有矛盾
              - 0.0-0.3: 基本不匹配，应予排除

              ## evaluation 评估说明
              简要说明为什么给出这个分数，关键推理过程。

              ## isBest 标记
              必须且只能标记一条为 true，选择最值得优先验证的假设。

              ## 输出格式
              [{"hypothesis":"原假设","score":0.85,"evaluation":"评估依据","isBest":false}]

              不要输出markdown代码块标记。""";
            String userPrompt = "## 用户问题\n" + input + "\n\n## 假设列表\n" + Jsons.toJson(hyps) +
                (evidence.isEmpty() ? "" : "\n\n## 已有证据\n" + Jsons.toJson(evidence));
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
              你是运维工具选择专家。为验证诊断假设推荐最合适的工具。

              ## 你的任务
              从可用工具列表中，为给定的诊断假设选择 1-3 个最合适的验证工具。

              ## 选择原则
              1. 优先选择只读/查询类工具，避免写操作
              2. 选择能直接获取假设所需验证数据的工具
              3. 如果多个工具都能验证，选最简单、最快的那个
              4. 按验证优先级排列（priority: 1=最先执行）

              ## toolArgs 参数
              工具参数（args）必须根据假设内容合理填写，不要留空对象。
              例如：验证"磁盘空间不足"假设 → {"tool":"os.disk.usage","args":{}}
              验证"某进程CPU高"假设 → {"tool":"os.process.top","args":{"count":5}}

              ## reason 理由
              简要说明为什么推荐这个工具来验证该假设。

              ## 输出格式
              [{"tool":"os.disk.usage","args":{},"reason":"获取磁盘使用率以验证空间不足假设","priority":1}]

              不要输出markdown代码块标记。""";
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
