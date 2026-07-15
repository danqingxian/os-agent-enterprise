package com.osagent.backend.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.osagent.backend.common.Jsons;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

@Component
public class LlmGateway {
    private static final Logger log = LoggerFactory.getLogger(LlmGateway.class);
    private final ObjectMapper om = new ObjectMapper();

    @Value("${app.llm.provider:mock}") String provider;
    @Value("${app.llm.model:qwen-plus}") String model;
    @Value("${app.llm.api-key:}") String apiKey;
    @Value("${app.llm.base-url:https://dashscope.aliyuncs.com/compatible-mode/v1}") String baseUrl;

    private WebClient client() {
        return WebClient.builder().baseUrl(baseUrl).defaultHeader("Authorization", "Bearer " + apiKey).build();
    }

    /** 调LLM返回结构化JSON（非流式），自动清理```json包装 */
    public Map<String,Object> chatForJson(String systemPrompt, String userPrompt) {
        String caller = inferCaller(systemPrompt);
        log.info("[LLM:JSON:{}] 请求, provider={}, model={}, baseUrl={}, system={}chars, user={}chars",
            caller, provider, model, baseUrl, systemPrompt.length(), userPrompt.length());
        long t0 = System.currentTimeMillis();
        String raw = chat(systemPrompt, userPrompt + "\n请严格输出JSON格式，不要用markdown代码块包裹。");
        long elapsed = System.currentTimeMillis() - t0;
        // 清理可能残留的 ```json ... ``` 包装
        String json = raw.trim();
        if (json.startsWith("```")) {
            json = json.replaceAll("^```(?:json)?\\s*", "").replaceAll("\\s*```$", "");
        }
        try {
            Object parsed = om.readValue(json, Object.class);
            if (parsed instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map) {
                log.info("[LLM:JSON:{}] 成功, {}items, {}ms", caller, list.size(), elapsed);
                return Map.of("items", parsed);
            }
            if (parsed instanceof Map<?,?> m) {
                log.info("[LLM:JSON:{}] 成功, {}keys, {}ms", caller, ((Map<?,?>)m).size(), elapsed);
                return (Map<String,Object>) m;
            }
            log.warn("[LLM:JSON:{}] 非预期类型, {}ms, raw前100字: {}", caller, elapsed, json.substring(0, Math.min(100, json.length())));
            return Map.of("raw", parsed);
        } catch (Exception e) {
            log.warn("[LLM:JSON:{}] 解析失败 {}, raw前200字: {}", caller, e.getMessage(), raw.substring(0, Math.min(200, raw.length())));
            return Map.of("error", "JSON解析失败: " + e.getMessage(), "raw", raw);
        }
    }

    private String inferCaller(String systemPrompt) {
        if (systemPrompt.contains("意图识别")) return "INTENT";
        if (systemPrompt.contains("工具规划") || systemPrompt.contains("tool selection")) return "PLAN";
        if (systemPrompt.contains("安全审查") || systemPrompt.contains("safety") && systemPrompt.contains("决策")) return "SAFETY";
        if (systemPrompt.contains("评估") && systemPrompt.contains("假设")) return "ToT-EVAL";
        if (systemPrompt.contains("故障诊断") && systemPrompt.contains("假设")) return "ToT-GEN";
        if (systemPrompt.contains("质量审核")) return "REFLECT";
        return "JSON";
    }

    public boolean isMock() {
        boolean mock = "mock".equalsIgnoreCase(provider) || apiKey.isBlank();
        if (mock) log.debug("[LLM] Mock模式: provider={}, apiKey.blank={}", provider, apiKey.isBlank());
        return mock;
    }

    /** 同步请求 LLM 分析 */
    public String chat(String systemPrompt, String userPrompt) {
        if (isMock()) return mockChat(systemPrompt, userPrompt);
        long t0 = System.currentTimeMillis();
        String apiUrl = baseUrl + "/chat/completions";
        log.info("[LLM:SYNC] 请求 {} model={}, prompt={}chars(system)+{}chars(user)",
            apiUrl, model, systemPrompt.length(), userPrompt.length());
        try {
            Map<String,Object> body = Map.of("model", model, "messages", List.of(
                Map.of("role","system","content", systemPrompt),
                Map.of("role","user","content", userPrompt)
            ));
            String resp = Mono.fromCallable(() -> client().post().uri("/chat/completions")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                .retrieve().bodyToMono(String.class)
                .block(Duration.ofSeconds(60)))
                .subscribeOn(Schedulers.boundedElastic())
                .block(Duration.ofSeconds(90));
            long elapsed = System.currentTimeMillis() - t0;
            int respLen = resp == null ? 0 : resp.length();
            log.info("[LLM:SYNC] 响应 {}ms, respSize={}chars", elapsed, respLen);
            if (respLen > 0 && log.isDebugEnabled()) log.debug("[LLM:SYNC] 原始响应前300字: {}", resp.substring(0, Math.min(300, respLen)));
            var tree = om.readTree(resp);
            String content = tree.path("choices").get(0).path("message").path("content").asText("");
            if (content.isEmpty()) {
                // 尝试打印完整响应结构以便排查
                log.warn("[LLM:SYNC] 响应内容为空! finishReason={}, resp前500字: {}",
                    tree.path("choices").get(0).path("finish_reason").asText("?"),
                    resp.substring(0, Math.min(500, respLen)));
            }
            return content;
        } catch (Exception e) {
            long elapsed = System.currentTimeMillis() - t0;
            log.error("[LLM:SYNC] 失败 {}ms, url={}, model={}, error={}",
                elapsed, apiUrl, model, e.toString());
            return mockAnalyze(userPrompt);
        }
    }

    /** 流式请求 LLM，返回 Flux<String> 逐块输出 */
    public Flux<String> chatStream(String systemPrompt, String userPrompt) {
        if (isMock()) return mockStream(userPrompt);
        long t0 = System.currentTimeMillis();
        String apiUrl = baseUrl + "/chat/completions";
        log.info("[LLM:STREAM] 请求 {} model={}, stream=true, prompt={}chars(system)+{}chars(user)",
            apiUrl, model, systemPrompt.length(), userPrompt.length());
        try {
            Map<String,Object> body = Map.of("model", model, "stream", true, "messages", List.of(
                Map.of("role","system","content", systemPrompt),
                Map.of("role","user","content", userPrompt)
            ));
            AtomicInteger lineCount = new AtomicInteger(0);
            AtomicInteger parseFailCount = new AtomicInteger(0);
            AtomicInteger chunkCount = new AtomicInteger(0);
            StringBuilder totalContent = new StringBuilder();

            return client().post().uri("/chat/completions")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                .retrieve().bodyToFlux(String.class)
                .doOnNext(line -> {
                    int n = lineCount.incrementAndGet();
                    if (n <= 3) log.info("[LLM:STREAM] 收到第{}行({}chars): {}", n, line.length(), line.trim().substring(0, Math.min(150, line.trim().length())));
                })
                .takeUntil(line -> "[DONE]".equals(line.trim()))
                .filter(line -> {
                    String t = line.trim();
                    return (t.startsWith("data:") || t.startsWith("{")) && !t.contains("[DONE]");
                })
                .map(line -> {
                    try {
                        String json = line.trim();
                        if (json.startsWith("data:")) json = json.substring(5).trim();
                        var node = om.readTree(json);
                        var delta = node.path("choices").get(0).path("delta").path("content");
                        if (delta.isMissingNode() || delta.isNull()) {
                            // 首尾 chunk 可能不含 content（如含 finish_reason），或 content 为 null
                            String fr = node.path("choices").get(0).path("finish_reason").asText("");
                            if (!fr.isEmpty()) log.info("[LLM:STREAM] finish_reason={}", fr);
                            return "";
                        }
                        String text = delta.asText();
                        chunkCount.incrementAndGet();
                        totalContent.append(text);
                        return text;
                    } catch (Exception e) {
                        parseFailCount.incrementAndGet();
                        if (parseFailCount.get() <= 1) log.warn("[LLM:STREAM] 第{}行解析失败: {} → {}", parseFailCount.get(), line.trim().substring(0, Math.min(100, line.trim().length())), e.getMessage());
                        return "";
                    }
                })
                .filter(s -> !s.isEmpty())
                .doOnComplete(() -> {
                    long elapsed = System.currentTimeMillis() - t0;
                    log.info("[LLM:STREAM] 完成 {}ms, 收到{}行, 解析失败{}行, 有效chunk={}个, 总内容={}chars",
                        elapsed, lineCount.get(), parseFailCount.get(), chunkCount.get(), totalContent.length());
                })
                .doOnError(e -> {
                    long elapsed = System.currentTimeMillis() - t0;
                    log.error("[LLM:STREAM] 流异常 {}ms, 收到{}行, 有效={}chunks, url={}, error={}",
                        elapsed, lineCount.get(), chunkCount.get(), apiUrl, e.toString());
                })
                .onErrorResume(e -> {
                    log.warn("[LLM:STREAM] 降级mock, error={}", e.getMessage());
                    return mockStream(userPrompt);
                });
        } catch (Exception e) {
            long elapsed = System.currentTimeMillis() - t0;
            log.error("[LLM:STREAM] 初始化失败 {}ms, url={}, model={}, error={}", elapsed, apiUrl, model, e.toString());
            return mockStream(userPrompt);
        }
    }

    private String mockChat(String systemPrompt, String userPrompt) {
        log.debug("[LLM:MOCK] chat, system={}chars, user={}chars", systemPrompt.length(), userPrompt.length());
        if (systemPrompt.contains("意图识别") || systemPrompt.contains("intent")) return mockIntent(userPrompt);
        if (systemPrompt.contains("工具规划") || systemPrompt.contains("planning") || systemPrompt.contains("tool selection")) return mockPlan(userPrompt);
        if (systemPrompt.contains("安全审查") || systemPrompt.contains("safety")) return "{\"decision\":\"ALLOW\",\"riskLevel\":\"LOW\",\"reasons\":[],\"riskSignals\":[]}";
        return mockAnalyze(userPrompt);
    }
    private String mockAnalyze(String userPrompt) {
        String input = userPrompt.toLowerCase();
        if (input.contains("磁盘") || input.contains("空间")) {
            return "根据分析，根分区 /dev/sda1 使用率已达 95%（21G总量，已用19G，仅剩1.1G）。\n\n"
                + "主要发现：\n1. **根分区高占用**：95%使用率已触发告警阈值\n2. **/boot分区正常**\n3. **/data分区正常**\n\n"
                + "建议：\n- 检查 /var/log 目录日志文件大小\n- 清理旧的系统日志和临时文件\n- 使用 `du -sh /* 2>/dev/null | sort -rh | head -10` 定位大目录";
        }
        if (input.contains("端口") || input.contains("8080")) {
            return "端口检查结果：8080端口已被 os-agent-backend (java进程) 占用，运行正常。\n\n其他常用端口：22(SSH)正常，3306(MySQL)正常，8090(Executor)需确认。\n\n未发现异常端口占用。";
        }
        if (input.contains("负载") || input.contains("cpu")) {
            return "系统负载分析：当前CPU使用率正常，无明显异常进程。建议持续监控负载趋势，关注高负载时段是否有定时任务触发。";
        }
        if (input.contains("服务") || input.contains("nginx")) {
            return "服务状态检查：Nginx运行正常，已持续运行15天以上。活跃连接128，错误日志无异常，配置重载3天前。所有检查项通过。";
        }
        return "诊断完成。根据收集到的系统信息，当前系统运行状态正常，未发现明显异常。\n\n如需深入分析特定问题（磁盘、进程、网络、服务等），请进一步说明具体需求。";
    }

    private String mockIntent(String input) {
        String lower = input.toLowerCase();
        String type = (lower.contains("清理")||lower.contains("删除")||lower.contains("重启")) ? "CHANGE" : "QUERY";
        List<String> objs = new ArrayList<>();
        if (lower.contains("磁盘")||lower.contains("空间")) objs.add("disk");
        if (lower.contains("进程")||lower.contains("cpu")||lower.contains("负载")||lower.contains("内存")) objs.add("process");
        if (lower.contains("端口")||lower.contains("网络")||lower.contains("连接")) objs.add("network");
        if (lower.contains("nginx")||lower.contains("服务")) objs.add("service");
        if (lower.contains("日志")||lower.contains("异常")||lower.contains("journal")) objs.add("log");
        if (objs.isEmpty()) objs.add("system");
        return "{\"intentType\":\""+type+"\",\"targetObjects\":"+Jsons.toJson(objs)+",\"entities\":{},\"summary\":\"mock intent\"}";
    }

    private String mockPlan(String input) {
        String lower = input.toLowerCase();
        String type = (lower.contains("清理")||lower.contains("删除")||lower.contains("重启")) ? "CHANGE" : "QUERY";
        StringBuilder steps = new StringBuilder("[");
        if (lower.contains("disk")||lower.contains("系统")||lower.contains("空间")) {
            steps.append("{\"id\":\"s1\",\"type\":\"observe\",\"tool\":\"os.disk.usage\",\"args\":{},\"reason\":\"检查磁盘使用率\"},");
            steps.append("{\"id\":\"s2\",\"type\":\"observe\",\"tool\":\"os.disk.find_large_files\",\"args\":{\"path\":\"/var/log\",\"minSizeMb\":100},\"reason\":\"查找大文件\"},");
        }
        if (lower.contains("进程")||lower.contains("系统")) steps.append("{\"id\":\"s3\",\"type\":\"observe\",\"tool\":\"os.process.zombie_scan\",\"args\":{},\"reason\":\"检查进程状态\"},");
        if (lower.contains("端口")||lower.contains("网络")) steps.append("{\"id\":\"s4\",\"type\":\"observe\",\"tool\":\"os.net.ports\",\"args\":{},\"reason\":\"检查端口占用\"},");
        if (lower.contains("日志")) steps.append("{\"id\":\"s5\",\"type\":\"observe\",\"tool\":\"os.log.journal_query\",\"args\":{\"limit\":50},\"reason\":\"查询系统日志\"},");
        if (steps.length() > 1) steps.setLength(steps.length() - 1);
        steps.append("]");
        String risk = type.equals("CHANGE") ? "HIGH" : "LOW";
        return "{\"steps\":"+steps.toString()+",\"riskLevel\":\""+risk+"\",\"requiresApproval\":"+(type.equals("CHANGE")?"true":"false")+"}";
    }

    private Flux<String> mockStream(String userPrompt) {
        log.debug("[LLM:MOCK] stream, prompt={}chars", userPrompt.length());
        String full = mockAnalyze(userPrompt);
        return Flux.fromArray(full.split("")).delayElements(Duration.ofMillis(25));
    }
}
