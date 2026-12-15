package com.osagent.backend.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.osagent.backend.common.Jsons;
import com.osagent.backend.service.ModelConfigService;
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
    /** 单次 LLM 同步调用超时（秒）；deepseek-v4 默认开启思考模式较慢，结构化输出场景会关闭思考链 */
    @Value("${app.llm.timeout-seconds:120}") int timeoutSeconds;

    private final ModelConfigService modelConfigs;

    public LlmGateway(ModelConfigService modelConfigs) {
        this.modelConfigs = modelConfigs;
    }

    // ===== 动态模型配置：优先使用数据库 model_configs 中启用的模型，未配置时回退到 application.yml =====
    private ModelConfigService.ModelConfig activeCfg() {
        return modelConfigs.currentChat();
    }
    private String activeProvider() { var c = activeCfg(); return c != null && !c.provider().isBlank() ? c.provider() : provider; }
    private String activeModel()   { var c = activeCfg(); return c != null && !c.name().isBlank()       ? c.name()       : model; }
    private String activeBaseUrl() { var c = activeCfg(); return c != null && !c.baseUrl().isBlank()    ? c.baseUrl()    : baseUrl; }
    private String activeApiKey()  { var c = activeCfg(); return c != null && !c.apiKey().isBlank()     ? c.apiKey()     : apiKey; }

    private WebClient client() {
        return WebClient.builder().baseUrl(activeBaseUrl()).defaultHeader("Authorization", "Bearer " + activeApiKey()).build();
    }

    /** 调LLM返回结构化JSON（非流式）：自动清理```json包装、截取内嵌JSON；deepseek 下关闭思考链并启用 json_object */
    public Map<String,Object> chatForJson(String systemPrompt, String userPrompt) {
        String caller = inferCaller(systemPrompt);
        log.info("[LLM:JSON:{}] 请求, provider={}, model={}, baseUrl={}, system={}chars, user={}chars",
            caller, activeProvider(), activeModel(), activeBaseUrl(), systemPrompt.length(), userPrompt.length());
        long t0 = System.currentTimeMillis();
        String raw = chatJson(systemPrompt, userPrompt + "\n请严格输出JSON格式，不要用markdown代码块包裹。");
        long elapsed = System.currentTimeMillis() - t0;
        String json = extractJson(raw);
        if (json == null) {
            log.warn("[LLM:JSON:{}] 解析失败(非JSON文本), raw前200字: {}", caller, raw.substring(0, Math.min(200, raw.length())));
            return Map.of("error", "JSON解析失败: 模型未返回JSON", "raw", raw);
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

    /**
     * 从模型输出中提取 JSON：整体可解析则直接返回；否则截取第一个平衡的 JSON 对象/数组，
     * 兼容模型在 JSON 前输出思考链/说明文字的情况（deepseek-v4 思考模式常见）。
     */
    private String extractJson(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String json = raw.trim();
        if (json.startsWith("```")) {
            json = json.replaceAll("^```(?:json)?\\s*", "").replaceAll("\\s*```$", "").trim();
        }
        if (json.isEmpty()) return null;
        if (json.startsWith("{") || json.startsWith("[")) {
            try { om.readTree(json); return json; } catch (Exception ignored) { /* 继续尝试截取 */ }
        }
        int start = -1;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '{' || c == '[') { start = i; break; }
        }
        if (start < 0) return null;
        char open = json.charAt(start);
        char close = open == '{' ? '}' : ']';
        int depth = 0;
        for (int i = start; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == open) depth++;
            else if (c == close) { depth--; if (depth == 0) return json.substring(start, i + 1); }
        }
        return null;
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
        return "mock".equalsIgnoreCase(activeProvider());
    }

    private static IllegalStateException unavailable() {
        return new IllegalStateException("未配置可用模型，无法生成诊断。可在新版工作台使用无模型巡检工作流。");
    }

    /** 同步请求 LLM 分析 */
    public String chat(String systemPrompt, String userPrompt) {
        if (isMock() || activeApiKey().isBlank()) throw unavailable();
        return chatInternal(systemPrompt, userPrompt, false);
    }

    /** JSON 模式：deepseek 下关闭思考链 + 强制 json_object；mock 时返回结构化 mock */
    private String chatJson(String systemPrompt, String userPrompt) {
        if (isMock()) return mockJson(systemPrompt, userPrompt);
        if (activeApiKey().isBlank()) throw unavailable();
        return chatInternal(systemPrompt, userPrompt, true);
    }

    /** 同步调用底层实现。jsonMode=true 表示结构化输出场景（关闭 deepseek 思考链、启用 json_object 加速并保证合法 JSON） */
    private String chatInternal(String systemPrompt, String userPrompt, boolean jsonMode) {
        long t0 = System.currentTimeMillis();
        String apiUrl = activeBaseUrl() + "/chat/completions";
        log.info("[LLM:SYNC] 请求 {} model={}, jsonMode={}, prompt={}chars(system)+{}chars(user)",
            apiUrl, activeModel(), jsonMode, systemPrompt.length(), userPrompt.length());
        try {
            Map<String,Object> body = new LinkedHashMap<>();
            body.put("model", activeModel());
            body.put("messages", List.of(
                Map.of("role","system","content", systemPrompt),
                Map.of("role","user","content", userPrompt)
            ));
            if (jsonMode && activeProvider().toLowerCase().contains("deepseek")) {
                // deepseek-v4 默认开启思考模式，导致耗时较长且可能前置说明文字；结构化输出场景关闭思考链并强制合法 JSON
                body.put("thinking", Map.of("type", "disabled"));
                body.put("response_format", Map.of("type", "json_object"));
            }
            String resp = Mono.fromCallable(() -> client().post().uri("/chat/completions")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                .retrieve().bodyToMono(String.class)
                .block(Duration.ofSeconds(timeoutSeconds)))
                .subscribeOn(Schedulers.boundedElastic())
                .block(Duration.ofSeconds(timeoutSeconds + 30L));
            long elapsed = System.currentTimeMillis() - t0;
            int respLen = resp == null ? 0 : resp.length();
            log.info("[LLM:SYNC] 响应 {}ms, respSize={}chars", elapsed, respLen);
            if (respLen > 0 && log.isDebugEnabled()) log.debug("[LLM:SYNC] 原始响应前300字: {}", resp.substring(0, Math.min(300, respLen)));
            var tree = om.readTree(resp);
            String content = tree.path("choices").get(0).path("message").path("content").asText("");
            if (content.isBlank()) throw new IllegalStateException("empty completion");
            return content;
        } catch (Exception e) {
            log.warn("[LLM:SYNC] 模型请求失败，耗时 {}ms，类型 {}", System.currentTimeMillis() - t0, e.getClass().getSimpleName());
            throw new IllegalStateException("模型请求失败或返回空结果，未生成诊断。");
        }
    }

    /** 流式请求 LLM，返回 Flux<String> 逐块输出 */
    public Flux<String> chatStream(String systemPrompt, String userPrompt) {
        if (isMock() || activeApiKey().isBlank()) return Flux.error(unavailable());
        long t0 = System.currentTimeMillis();
        String apiUrl = activeBaseUrl() + "/chat/completions";
        log.info("[LLM:STREAM] 请求 {} model={}, stream=true, prompt={}chars(system)+{}chars(user)",
            apiUrl, activeModel(), systemPrompt.length(), userPrompt.length());
        try {
            Map<String,Object> body = new LinkedHashMap<>();
            body.put("model", activeModel());
            body.put("stream", true);
            body.put("messages", List.of(
                Map.of("role","system","content", systemPrompt),
                Map.of("role","user","content", userPrompt)
            ));
            if (activeProvider().toLowerCase().contains("deepseek")) {
                body.put("thinking", Map.of("type", "disabled"));
            }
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
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .switchIfEmpty(Flux.error(new IllegalStateException("empty completion")))
                .onErrorMap(e -> {
                    log.warn("[LLM:STREAM] 模型响应中断，类型 {}", e.getClass().getSimpleName());
                    return new IllegalStateException("模型响应中断或内容为空，未生成完整诊断。");
                });
        } catch (Exception e) {
            return Flux.error(new IllegalStateException("模型请求初始化失败，未生成诊断。"));
        }
    }

    /** 显式 mock 模式仅用于离线路由测试，不生成诊断、审批决定或观察结果。 */
    private String mockJson(String systemPrompt, String userPrompt) {
        if (systemPrompt.contains("意图识别") || systemPrompt.contains("intent")) return mockIntent(userPrompt);
        if (systemPrompt.contains("工具规划") || systemPrompt.contains("planning") || systemPrompt.contains("tool selection")) return mockPlan(userPrompt);
        if (systemPrompt.contains("追问识别") || systemPrompt.contains("延续或追问")) return mockFollowUp(userPrompt);
        throw unavailable();
    }

    /** Mock 追问判断：按输入是否含承接性措辞或指代词做启发式判定 */
    private String mockFollowUp(String userPrompt) {
        String lower = userPrompt.toLowerCase();
        boolean follow = lower.contains("继续") || lower.contains("好的") || lower.contains("还有")
                || lower.contains("也") || lower.contains("再") || lower.contains("它")
                || lower.contains("这个") || lower.contains("那") || lower.contains("接着")
                || lower.contains("下一步") || lower.contains("确认") || lower.contains("可以")
                || lower.contains("帮我") && lower.contains("再");
        return "{\"isFollowUp\":" + follow + ",\"confidence\":" + (follow ? "0.85" : "0.2")
                + ",\"reason\":\"mock 追问判断\"}";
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
}
