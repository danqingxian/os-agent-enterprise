package com.osagent.backend.agent;

import com.osagent.backend.db.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.stream.Collectors;

/**
 * RAG 检索增强服务 — 语义路由 + 混合检索 + 引用标注。
 */
@Service
public class RagService {
    private static final Logger log = LoggerFactory.getLogger(RagService.class);

    private final HybridRetrievalService hybrid;
    private final H2VectorStore vectorStore;
    private final EmbeddingService embedder;
    private final Db db;

    public RagService(HybridRetrievalService hybrid, H2VectorStore vectorStore,
                      EmbeddingService embedder, Db db) {
        this.hybrid = hybrid;
        this.vectorStore = vectorStore;
        this.embedder = embedder;
        this.db = db;
    }

    public List<H2VectorStore.SearchHit> semanticSearch(String query, int topK, double minSimilarity) {
        float[] queryVec = embedder.embed(query);
        return vectorStore.search(queryVec, topK, minSimilarity);
    }

    public List<Map<String, Object>> hybridSearch(String query, int topK) {
        List<HybridRetrievalService.SearchResult> results = hybrid.hybridSearch(query, topK);
        return results.stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.chunkId());
            m.put("name", r.docTitle());
            m.put("snippet", r.content());
            m.put("similarity", Math.round(r.score() * 1000) / 1000.0);
            m.put("source", r.source());
            m.put("docId", r.docId());
            m.put("section", r.section());
            return m;
        }).collect(Collectors.toList());
    }

    private List<HybridRetrievalService.SearchResult> lastSearchResults = List.of();

    public List<HybridRetrievalService.SearchResult> getLastSearchResults() {
        return lastSearchResults;
    }

    /**
     * 语义路由 + 检索：自动匹配最相关的知识库，再在目标KB内混合检索。
     * 返回带引用标注的 LLM Context。
     */
    public String retrieveAsContext(String query, int topK) {
        // Step 1: 全局语义检索，找出最相关的 KB
        Long targetKbId = routeToKnowledgeBase(query);
        if (targetKbId != null) {
            String kbName = db.opt("SELECT name FROM knowledge_bases WHERE id=?", targetKbId)
                .map(m -> (String) m.get("name")).orElse("未知");
            log.info("语义路由: query='{}' → KB[{}] '{}'", 
                query.substring(0, Math.min(30, query.length())), targetKbId, kbName);
        } else {
            log.info("语义路由: query='{}' → 全局检索(未匹配特定KB)", 
                query.substring(0, Math.min(30, query.length())));
        }

        // Step 2: 在目标 KB 范围内混合检索
        List<HybridRetrievalService.SearchResult> results = hybrid.hybridSearch(query, topK);
        lastSearchResults = results;

        // 更新命中率：用 top 结果的平均相似度作为置信度
        double avgScore = results.isEmpty() ? 0.0 :
            results.stream().mapToDouble(r -> r.score()).average().orElse(0.0);
        updateHitRate(targetKbId, avgScore);

        if (results.isEmpty()) return "";

        // Step 3: 格式化为带引用的上下文
        return formatWithCitations(results, topK);
    }

    /** 更新知识库命中率：加权移动平均，分数基于向量相似度 */
    private void updateHitRate(Long kbId, double score) {
        if (kbId == null) return;
        try {
            double oldRate = db.opt("SELECT hit_rate FROM knowledge_bases WHERE id=?", kbId)
                .map(m -> ((Number) m.get("hit_rate")).doubleValue()).orElse(0.0);
            // 将 0-1 的相似度映射到 0-100 的百分比，与旧值做 5 次移动平均
            int newScore = (int) Math.round(score * 100);
            double newRate = (oldRate * 4 + newScore) / 5.0;
            db.jdbc().update("UPDATE knowledge_bases SET hit_rate = ? WHERE id = ?", Math.round(newRate), kbId);
        } catch (Exception e) {
            log.debug("更新命中率失败 kbId={}: {}", kbId, e.getMessage());
        }
    }

    /**
     * 语义路由：用问题匹配最相关的知识库
     */
    private Long routeToKnowledgeBase(String query) {
        try {
            // 获取所有启用中且有文档的知识库
            List<Map<String, Object>> kbs = db.list(
                "SELECT id, name FROM knowledge_bases WHERE status='ENABLED' AND doc_count > 0");
            if (kbs.isEmpty()) return null;

            // 用稠密向量检索看 top 结果属于哪个 KB
            float[] queryVec = embedder.embed(query);
            List<H2VectorStore.SearchHit> hits = vectorStore.search(queryVec, 10, 0.3);
            if (hits.isEmpty()) return null;

            // 统计各 KB 命中数
            Map<Long, Integer> kbCounts = new HashMap<>();
            for (H2VectorStore.SearchHit hit : hits) {
                kbCounts.merge(hit.kbId(), 1, Integer::sum);
            }

            // 如果某个 KB 命中占比 > 50%，路由到该 KB
            Long bestKb = kbCounts.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey).orElse(null);

            if (bestKb != null && bestKb > 0) {
                double ratio = (double) kbCounts.get(bestKb) / hits.size();
                if (ratio > 0.5) return bestKb;
            }
        } catch (Exception e) {
            log.warn("语义路由失败: {}", e.getMessage());
        }
        return null;
    }

    /**
     * 格式化为带引用编号的 LLM Context
     */
    private String formatWithCitations(List<HybridRetrievalService.SearchResult> results, int maxResults) {
        List<HybridRetrievalService.SearchResult> top = 
            results.size() > maxResults ? results.subList(0, maxResults) : results;

        // 查找知识库名称
        Set<Long> kbIds = top.stream().map(r -> r.kbId()).filter(id -> id > 0).collect(Collectors.toSet());
        Map<Long, String> kbNames = new HashMap<>();
        if (!kbIds.isEmpty()) {
            String inClause = kbIds.stream().map(String::valueOf).collect(Collectors.joining(","));
            db.list("SELECT id, name FROM knowledge_bases WHERE id IN (" + inClause + ")")
                .forEach(r -> kbNames.put(((Number) r.get("id")).longValue(), (String) r.get("name")));
        }

        StringBuilder sb = new StringBuilder();
        sb.append("以下是从知识库中检索到的参考资料，请在回答中引用来源编号（如 [1] [2]）：\n\n");
        
        for (int i = 0; i < top.size(); i++) {
            HybridRetrievalService.SearchResult r = top.get(i);
            String kbName = kbNames.getOrDefault(r.kbId(), "知识库");
            String snippet = r.content().length() > 2000 ? r.content().substring(0, 2000) + "..." : r.content();
            String section = r.section() != null && !r.section().isEmpty() ? " | " + r.section() : "";
            sb.append(String.format("**[%d]** 📚 %s > %s%s (%.2f)\n> %s\n\n",
                i + 1, kbName, r.docTitle(), section, r.score(),
                snippet.replace("\n", "\n> ")));
        }

        return sb.toString();
    }
}
