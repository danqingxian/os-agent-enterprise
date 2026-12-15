package com.osagent.backend.service;

import com.osagent.backend.agent.LlmGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * 追问识别器：判断用户当前输入是否为上一轮任务的延续/追问，而非全新话题。
 *
 * 相比旧的纯关键词匹配（"继续/好的/需要…"），本类用 LLM 对「上一轮对话上下文」与
 * 「当前输入」做语义关联性判断：关联性高 → 识别为追问（注入会话记忆承接上下文）；
 * 关联性低 → 判定为新话题（无记忆回答，走常规意图分析）。
 *
 * 兜底策略：LLM 调用失败时降级回关键词匹配，保证不回归原行为。
 */
@Service
public class FollowUpDetector {
    private static final Logger log = LoggerFactory.getLogger(FollowUpDetector.class);
    private static final Pattern REFERENTIAL_OBJECT = Pattern.compile(
        "(?:这个|该|那个|刚才(?:的)?|上面(?:的)?|上述|前面(?:的)?)(?:文件|日志|目录|配置|服务|端口|进程|结果)|"
            + "(?:文件|日志|目录|配置|服务|端口|进程|结果).{0,4}(?:这个|该|那个)");
    private static final Pattern FOLLOW_UP_ACTION = Pattern.compile(
        "删除|删掉|删了|清理|修改|改成|读取|查看|检查|复制|移动|重命名|压缩|解压|停止|重启|继续|接着|再");
    private final LlmGateway llm;

    /** 关联性阈值：LLM 给出的 confidence 达到该值才判定为追问 */
    @Value("${app.followup.confidence-threshold:0.6}")
    double confidenceThreshold;

    public FollowUpDetector(LlmGateway llm) { this.llm = llm; }

    /**
     * 判断当前输入是否为上一轮任务的追问。
     *
     * @return {isFollowUp: boolean, confidence: double, reason: string}
     */
    public Map<String, Object> detect(String currentInput, String sessionContext) {
        if (isDeterministicFollowUp(currentInput, sessionContext)) {
            return Map.of("isFollowUp", true, "confidence", 0.99,
                "reason", "明确指代上一轮对象");
        }
        String systemPrompt = """
            你是智能运维系统的「追问识别」模块。你的任务是判断用户当前输入是否是对上一轮对话任务的
            延续或追问，还是一个全新话题。

            ## 判定为追问（isFollowUp=true）的情形
            当前输入与「上一轮对话上下文」存在以下任一关系：
            - 继续/确认：如"继续""好的""可以""下一步"，要求继续执行上一任务
            - 补充说明：对上一任务补充参数、条件或范围（如上轮问磁盘，本轮说"也看看内存""内存也看下"）
            - 修正调整：要求修改上一任务的参数或做法（如"把阈值改成80%""再查一下8080端口"）
            - 追问细节：针对上一任务结果的进一步提问（如"为什么CPU这么高""还有别的异常吗"）
            - 换个说法重申同一诉求，或使用"它/这个/那/接着/再/也/还有"等指代上一任务的表述

            ## 判定为非追问（isFollowUp=false）的情形
            当前输入是与上一任务无关的全新话题（例如上轮在查磁盘，本轮突然问"明天天气如何"，
            或"帮我查另一个无关节点""给我讲个笑话"）。

            ## 输出格式（严格 JSON，不要用 markdown 代码块包裹）
            {
              "isFollowUp": true 或 false,
              "confidence": 0.0 到 1.0 之间的小数（你对判断的把握程度）,
              "reason": "一句话说明判断依据（20字以内）"
            }
            """;
        Map<String, Object> r = llm.chatForJson(systemPrompt,
            "【上一轮对话上下文】\n" + sessionContext + "\n\n【用户当前输入】\n" + currentInput);

        if (r == null || r.containsKey("error")) {
            log.warn("追问判断 LLM 失败，降级为关键词匹配: {}", r == null ? "null" : r.get("error"));
            return keywordFallback(currentInput);
        }

        boolean follow = Boolean.TRUE.equals(r.get("isFollowUp"))
            || "true".equalsIgnoreCase(String.valueOf(r.get("isFollowUp")));
        double conf = parseConfidence(r.get("confidence"));

        // 关联性不足时即使 LLM 返回 true 也降级为非追问（阈值过滤）
        if (follow && conf < confidenceThreshold) {
            follow = false;
        }

        String reason = r.get("reason") == null ? "" : String.valueOf(r.get("reason"));
        log.info("追问判断: isFollowUp={}, confidence={}, reason={}", follow, conf, reason);
        return Map.of("isFollowUp", follow, "confidence", conf, "reason", reason);
    }

    static boolean isDeterministicFollowUp(String input, String sessionContext) {
        if (input == null || input.isBlank() || sessionContext == null || sessionContext.isBlank()) {
            return false;
        }
        String value = input.trim();
        return REFERENTIAL_OBJECT.matcher(value).find()
            && FOLLOW_UP_ACTION.matcher(value).find();
    }

    private double parseConfidence(Object c) {
        try {
            if (c instanceof Number n) return n.doubleValue();
            if (c != null) return Double.parseDouble(String.valueOf(c));
        } catch (Exception ignored) {
        }
        return 0.5;
    }

    /** LLM 失败时的关键词兜底（与原 isContinuationInput 行为一致） */
    private Map<String, Object> keywordFallback(String input) {
        if (input == null) return Map.of("isFollowUp", false, "confidence", 0.0, "reason", "空输入");
        String t = input.trim();
        boolean hit = t.length() <= 10
            && t.matches("继续|继续吧|请继续|接着|接着来|需要|好的|好|嗯|是的|对|确认|可以|请确认|那就|下一步|是|行|ok|okay|yes|go\\s*on|next");
        return Map.of("isFollowUp", hit, "confidence", hit ? 0.9 : 0.0,
            "reason", hit ? "关键词命中" : "无关联");
    }
}
