package com.osagent.backend.agent;

import com.osagent.backend.db.Db;
import com.osagent.backend.common.Jsons;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import jakarta.annotation.PostConstruct;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;

@Component
public class VectorMemory {

    private static final Logger log = LoggerFactory.getLogger(VectorMemory.class);

    private final Db db;
    private final EmbeddingService embedder;

    /** LRU缓存：最大10000条，access-order淘汰 */
    private static final int MAX_CACHE = 10000;
    private final LinkedHashMap<Long, VectorEntry> cache = new LinkedHashMap<>(MAX_CACHE, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, VectorEntry> eldest) {
            if (size() > MAX_CACHE) {
                log.debug("LRU淘汰: id={}", eldest.getKey());
                return true;
            }
            return false;
        }
    };

    private static final int VECTOR_DIM = 256;
    private static final double SIMILARITY_THRESHOLD = 0.3;

    public VectorMemory(Db db, EmbeddingService embedder) {
        this.db = db;
        this.embedder = embedder;
    }

    @PostConstruct
    public void init() {
        log.info("VectorMemory (MySQL持久化+LRU) 初始化, maxCache={}", MAX_CACHE);
        loadRecent();
        log.info("VectorMemory 加载完成: {} 条缓存记忆", cache.size());
    }

    /** 存储一条语义记忆 — 同时写入MySQL和内存缓存 */
    public void store(Long sessionId, String text, String type, Map<String, Object> metadata) {
        try {
            float[] vec = embedder.embed(text);
            byte[] vecBlob = toBytes(vec);
            String metaJson = Jsons.toJson(metadata);
            String truncatedText = text.length() > 2000 ? text.substring(0, 2000) : text;

            long id = db.insert(
                "INSERT INTO vector_memory (session_id, text, type, metadata_json, vectors_blob, last_accessed, created_at) VALUES (?,?,?,?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                sessionId, truncatedText, type, metaJson, vecBlob
            );
            cache.put(id, new VectorEntry(id, truncatedText, type, vec, metadata));
        } catch (Exception e) {
            log.warn("存储向量记忆失败: {}", e.getMessage());
        }
    }

    /** 语义检索 — 遍历缓存，缓存不命中时从DB按需加载 */
    public List<SearchResult> search(String queryText, String typeFilter, int topK) {
        if (queryText == null || queryText.isBlank()) return List.of();
        float[] queryVec = embedder.embed(queryText);

        PriorityQueue<SearchResult> heap = new PriorityQueue<>(
            Comparator.comparingDouble(SearchResult::similarity));

        for (VectorEntry entry : cache.values()) {
            if (typeFilter != null && !typeFilter.equals(entry.type)) continue;
            double sim = EmbeddingService.cosineSimilarity(queryVec, entry.vec);
            if (sim >= SIMILARITY_THRESHOLD) {
                heap.offer(new SearchResult(entry.id, entry.text, entry.type, sim, entry.metadata));
                if (heap.size() > topK) heap.poll();
            }
        }

        // 缓存不命中时按需从DB加载最近条目
        if (heap.size() < topK) {
            loadRecent();
            for (VectorEntry entry : cache.values()) {
                if (typeFilter != null && !typeFilter.equals(entry.type)) continue;
                double sim = EmbeddingService.cosineSimilarity(queryVec, entry.vec);
                if (sim >= SIMILARITY_THRESHOLD) {
                    heap.offer(new SearchResult(entry.id, entry.text, entry.type, sim, entry.metadata));
                    if (heap.size() > topK) heap.poll();
                }
            }
        }

        // 更新访问时间
        for (SearchResult r : heap) {
            try {
                db.update("UPDATE vector_memory SET last_accessed=CURRENT_TIMESTAMP WHERE id=?", r.id());
            } catch (Exception ignored) {}
        }

        List<SearchResult> results = new ArrayList<>(heap);
        results.sort((a, b) -> Double.compare(b.similarity, a.similarity));
        return results;
    }

    public String retrieveAsContext(String queryText, int topK) {
        List<SearchResult> results = search(queryText, null, topK);
        if (results.isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("\n## 历史相似经验\n");
        for (int i = 0; i < results.size(); i++) {
            SearchResult r = results.get(i);
            sb.append(i + 1).append(". [相似度: ")
                .append(String.format("%.2f", r.similarity)).append("] ")
                .append(r.text).append("\n");
        }
        return sb.toString();
    }

    public Map<String, Object> getStats() {
        try {
            long dbTotal = ((Number) db.one("SELECT COUNT(*) as cnt FROM vector_memory").get("cnt")).longValue();
            return Map.of("cached", cache.size(), "dbTotal", dbTotal, "maxCache", MAX_CACHE);
        } catch (Exception e) {
            return Map.of("cached", cache.size(), "maxCache", MAX_CACHE);
        }
    }

    private void loadRecent() {
        try {
            List<Map<String, Object>> rows = db.list(
                "SELECT id, text, type, metadata_json, vectors_blob FROM vector_memory WHERE vectors_blob IS NOT NULL ORDER BY last_accessed DESC LIMIT 500");
            int loaded = 0;
            for (Map<String, Object> row : rows) {
                long id = ((Number) row.get("id")).longValue();
                if (cache.containsKey(id)) continue;
                try {
                    byte[] blob = (byte[]) row.get("vectors_blob");
                    float[] vec = blob != null ? fromBytes(blob) : embedder.embed(String.valueOf(row.get("text")));
                    String text = String.valueOf(row.getOrDefault("text", ""));
                    String type = String.valueOf(row.getOrDefault("type", ""));
                    String metaJson = String.valueOf(row.getOrDefault("metadata_json", "{}"));
                    Map<String, Object> meta = Jsons.map(metaJson);
                    cache.put(id, new VectorEntry(id, text, type, vec, meta));
                    loaded++;
                } catch (Exception ignored) {}
            }
            if (loaded > 0) log.debug("从MySQL增量加载 {} 条向量", loaded);
        } catch (Exception e) {
            log.warn("从MySQL加载向量失败: {}", e.getMessage());
        }
    }

    // ===== 向量序列化 =====

    private static byte[] toBytes(float[] vec) {
        ByteBuffer buf = ByteBuffer.allocate(vec.length * 4).order(ByteOrder.BIG_ENDIAN);
        for (float v : vec) buf.putFloat(v);
        return buf.array();
    }

    private static float[] fromBytes(byte[] blob) {
        float[] vec = new float[blob.length / 4];
        ByteBuffer buf = ByteBuffer.wrap(blob).order(ByteOrder.BIG_ENDIAN);
        for (int i = 0; i < vec.length; i++) vec[i] = buf.getFloat();
        return vec;
    }

    private static class VectorEntry {
        final Long id;
        final String text;
        final String type;
        final float[] vec;
        final Map<String, Object> metadata;

        VectorEntry(Long id, String text, String type, float[] vec, Map<String, Object> metadata) {
            this.id = id;
            this.text = text;
            this.type = type;
            this.vec = vec;
            this.metadata = metadata;
        }
    }

    public record SearchResult(Long id, String text, String type, double similarity, Map<String, Object> metadata) {}
}
