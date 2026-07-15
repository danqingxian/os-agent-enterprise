package com.osagent.backend.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.*;

/**
 * 多提供商 Embedding 服务。
 * 支持: ollama（本地免费）| openai 兼容（阿里云 DashScope 等）| mock（开发用）
 */
@Component
public class EmbeddingService {
    private static final Logger log = LoggerFactory.getLogger(EmbeddingService.class);
    private final ObjectMapper om = new ObjectMapper();

    @Value("${app.embedding.provider:ollama}")
    private String provider;

    @Value("${app.embedding.api-key:}")
    private String apiKey;

    @Value("${app.embedding.base-url:http://localhost:11434}")
    private String baseUrl;

    @Value("${app.embedding.model:nomic-embed-text}")
    private String model;

    @Value("${app.embedding.dimension:256}")
    private int vectorDim;

    private static final int OLLAMA_DIM = 768;  // nomic-embed-text 输出 768 维
    private static final int OPENAI_DIM = 1536; // text-embedding-v3 默认 1536 维

    private WebClient client() {
        return WebClient.builder().baseUrl(baseUrl)
            .defaultHeader("Authorization", "Bearer " + apiKey)
            .codecs(c -> c.defaultCodecs().maxInMemorySize(2 * 1024 * 1024))
            .build();
    }

    /**
     * 将文本转换为向量。
     * 自动降维到配置的 vectorDim（通过截断或填充）
     */
    public float[] embed(String text) {
        if (text == null || text.isBlank()) {
            return new float[vectorDim];
        }

        long t0 = System.currentTimeMillis();
        try {
            float[] raw = switch (provider.toLowerCase()) {
                case "ollama" -> embedOllama(text);
                case "openai", "dashscope", "siliconflow" -> embedOpenAI(text);
                default -> mockEmbed(text);
            };
            float[] vec = resizeVector(raw, vectorDim);
            log.debug("[EMBED] provider={} dim={}->{} {}ms", provider, raw.length, vec.length,
                System.currentTimeMillis() - t0);
            return vec;
        } catch (Exception e) {
            log.warn("[EMBED] {} 调用失败: {}，降级为 mock", provider, e.getMessage());
            return resizeVector(mockEmbed(text), vectorDim);
        }
    }

    /** 批量 Embedding（部分 API 支持批量，这里逐个调用） */
    public List<float[]> embedBatch(List<String> texts) {
        List<float[]> results = new ArrayList<>();
        for (String text : texts) {
            results.add(embed(text));
        }
        return results;
    }

    // ==================== Ollama ====================

    private float[] embedOllama(String text) {
        Map<String, Object> body = Map.of("model", model, "prompt", truncate(text, 8000));
        String resp = client().post().uri("/api/embeddings")
            .contentType(MediaType.APPLICATION_JSON).bodyValue(body)
            .retrieve().bodyToMono(String.class)
            .subscribeOn(Schedulers.boundedElastic())
            .block(Duration.ofSeconds(30));
        return parseOllamaResponse(resp);
    }

    private float[] parseOllamaResponse(String json) {
        try {
            var node = om.readTree(json);
            var arr = node.path("embedding");
            float[] vec = new float[arr.size()];
            for (int i = 0; i < vec.length; i++) {
                vec[i] = arr.get(i).floatValue();
            }
            return vec;
        } catch (Exception e) {
            throw new RuntimeException("解析Ollama响应失败: " + e.getMessage(), e);
        }
    }

    // ==================== OpenAI 兼容 ====================

    private float[] embedOpenAI(String text) {
        Map<String, Object> body = Map.of("model", model, "input", truncate(text, 8000));
        String resp = client().post().uri("/embeddings")
            .contentType(MediaType.APPLICATION_JSON).bodyValue(body)
            .retrieve().bodyToMono(String.class)
            .subscribeOn(Schedulers.boundedElastic())
            .block(Duration.ofSeconds(30));
        return parseOpenAIResponse(resp);
    }

    private float[] parseOpenAIResponse(String json) {
        try {
            var tree = om.readTree(json);
            var data = tree.path("data").get(0).path("embedding");
            float[] vec = new float[data.size()];
            for (int i = 0; i < vec.length; i++) {
                vec[i] = data.get(i).floatValue();
            }
            return vec;
        } catch (Exception e) {
            throw new RuntimeException("解析OpenAI响应失败: " + e.getMessage(), e);
        }
    }

    // ==================== Mock（开发用） ====================

    private float[] mockEmbed(String text) {
        float[] vec = new float[OLLAMA_DIM];
        int hash = text == null ? 0 : text.hashCode();
        Random rng = new Random(hash);
        for (int i = 0; i < vec.length; i++) {
            vec[i] = (rng.nextFloat() - 0.5f) * 2;
        }
        // 语义关键词强化
        String lower = text != null ? text.toLowerCase() : "";
        if (lower.contains("disk") || lower.contains("磁盘")) for (int i = 0; i < 40; i++) vec[i] *= 1.5f;
        if (lower.contains("memory") || lower.contains("内存")) for (int i = 50; i < 90; i++) vec[i] *= 1.5f;
        if (lower.contains("network") || lower.contains("网络")) for (int i = 100; i < 140; i++) vec[i] *= 1.5f;
        if (lower.contains("service") || lower.contains("服务")) for (int i = 150; i < 190; i++) vec[i] *= 1.5f;
        if (lower.contains("log") || lower.contains("日志")) for (int i = 200; i < 240; i++) vec[i] *= 1.5f;
        if (lower.contains("process") || lower.contains("进程")) for (int i = 250; i < 290; i++) vec[i] *= 1.5f;
        if (lower.contains("error") || lower.contains("错误") || lower.contains("故障")) for (int i = 300; i < 340; i++) vec[i] *= 1.5f;
        if (lower.contains("config") || lower.contains("配置")) for (int i = 350; i < 390; i++) vec[i] *= 1.5f;
        if (lower.contains("security") || lower.contains("安全")) for (int i = 400; i < 440; i++) vec[i] *= 1.5f;
        if (lower.contains("database") || lower.contains("数据库") || lower.contains("sql")) for (int i = 450; i < 490; i++) vec[i] *= 1.5f;
        normalize(vec);
        return vec;
    }

    // ==================== 工具方法 ====================

    /** L2 归一化 */
    public static void normalize(float[] vec) {
        double norm = 0;
        for (float v : vec) norm += (double) v * v;
        norm = Math.sqrt(norm);
        if (norm > 0) {
            for (int i = 0; i < vec.length; i++) vec[i] /= norm;
        }
    }

    /** 向量降维/升维：截断或补零 */
    private static float[] resizeVector(float[] src, int targetDim) {
        if (src.length == targetDim) return src;
        float[] dst = new float[targetDim];
        int copyLen = Math.min(src.length, targetDim);
        System.arraycopy(src, 0, dst, 0, copyLen);
        return dst;
    }

    private static String truncate(String s, int max) {
        return s != null && s.length() > max ? s.substring(0, max) : s;
    }

    /** 余弦相似度 */
    public static double cosineSimilarity(float[] a, float[] b) {
        double dot = 0, normA = 0, normB = 0;
        int len = Math.min(a.length, b.length);
        for (int i = 0; i < len; i++) {
            dot += (double) a[i] * b[i];
            normA += (double) a[i] * a[i];
            normB += (double) b[i] * b[i];
        }
        return (normA > 0 && normB > 0) ? dot / (Math.sqrt(normA) * Math.sqrt(normB)) : 0;
    }
}
