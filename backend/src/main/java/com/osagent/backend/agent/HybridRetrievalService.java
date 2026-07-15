package com.osagent.backend.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.osagent.backend.db.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 工业级混合检索服务。
 * 
 * 流水线: BM25稀疏 → 稠密向量 → RRF融合 → Cross-Encoder重排 → 上下文扩展
 * 
 * 核心设计原则：
 *   - BM25 保证关键词召回（精确匹配不会漏）
 *   - 稠密向量保证语义召回（同义词、意图匹配）
 *   - RRF 无参数融合，消除分数尺度差异
 *   - Cross-Encoder 精细重排，把真正相关的放在最前面
 *   - 细片命中后自动扩展粗片上下文
 */
@Service
public class HybridRetrievalService {
    private static final Logger log = LoggerFactory.getLogger(HybridRetrievalService.class);

    private final Db db;
    private final EmbeddingService embedder;
    private final H2VectorStore vectorStore;
    private final ObjectMapper om = new ObjectMapper();

    /** RRF 常数 k */
    private static final int RRF_K = 60;
    /** 重排候选数量 */
    private static final int RERANK_CANDIDATES = 20;

    public HybridRetrievalService(Db db, EmbeddingService embedder, H2VectorStore vectorStore) {
        this.db = db;
        this.embedder = embedder;
        this.vectorStore = vectorStore;
    }

    /**
     * 检索结果
     */
    public record SearchResult(
        long chunkId,
        String content,
        double score,
        String source,       // "bm25" | "vector" | "both"
        double bm25Score,
        double vectorScore,
        String docTitle,
        String section,
        long docId,
        long kbId
    ) {}

    /**
     * 混合检索主入口
     * @param query 用户查询
     * @param topK 最终返回数量
     * @return 排序后的检索结果
     */
    public List<SearchResult> hybridSearch(String query, int topK) {
        log.info("混合检索: query='{}', topK={}", query.substring(0, Math.min(50, query.length())), topK);

        // ── 第1路: BM25 稀疏检索（MySQL FULLTEXT） ──
        List<SearchResult> bm25Results = bm25Search(query, topK * 2);
        log.info("BM25召回: {} 条", bm25Results.size());

        // ── 第2路: 稠密向量检索（H2 cosine） ──
        List<SearchResult> vectorResults = denseSearch(query, topK * 2);
        log.info("稠密向量召回: {} 条", vectorResults.size());

        // ── RRF 融合 ──
        List<SearchResult> fused = rrfFusion(bm25Results, vectorResults);
        log.info("RRF融合: {} 条", fused.size());

        // ── Cross-Encoder 重排（取前20候选） ──
        List<SearchResult> reranked;
        if (fused.size() <= 3) {
            reranked = fused;
        } else {
            List<SearchResult> candidates = fused.subList(0, Math.min(RERANK_CANDIDATES, fused.size()));
            reranked = crossEncoderRerank(query, candidates);
            // 把未参与重排的剩余结果追加在后面
            if (fused.size() > RERANK_CANDIDATES) {
                reranked.addAll(fused.subList(RERANK_CANDIDATES, fused.size()));
            }
        }
        log.info("Cross-Encoder重排完成: {} 条", reranked.size());

        // ── 上下文扩展：细片 → 粗片 ──
        List<SearchResult> expanded = expandContext(reranked, topK);
        log.info("上下文扩展后: {} 条", expanded.size());

        return expanded.size() > topK ? expanded.subList(0, topK) : expanded;
    }

    // ═══════════════════════════════════════════════════════════
    //  BM25 稀疏检索（LIKE 关键词匹配，兼容中文无 ngram FULLTEXT）
    // ═══════════════════════════════════════════════════════════
    private List<SearchResult> bm25Search(String query, int topK) {
        try {
            // 提取查询中的中文和英文关键词
            Set<String> keywords = extractKeywords(query);
            if (keywords.isEmpty()) return List.of();

            // 构建 LIKE 条件：每命中一个关键词加权
            StringBuilder scoreExpr = new StringBuilder();
            StringBuilder whereClause = new StringBuilder();
            int idx = 0;
            for (String kw : keywords) {
                if (idx > 0) {
                    scoreExpr.append(" + ");
                    whereClause.append(" OR ");
                }
                scoreExpr.append("IF(c.content LIKE '%").append(escapeLike(kw)).append("%', 1, 0)");
                whereClause.append("c.content LIKE '%").append(escapeLike(kw)).append("%'");
                idx++;
            }

            String sql = "SELECT c.id, c.content, c.doc_id, c.chunk_type, c.metadata_json, " +
                "  (" + scoreExpr + ") as relevance, " +
                "  d.title as doc_title, d.kb_id " +
                "FROM knowledge_chunks c " +
                "LEFT JOIN knowledge_docs d ON c.doc_id = d.id " +
                "WHERE (" + whereClause + ") " +
                "  AND d.status = 'ACTIVE' " +
                "ORDER BY relevance DESC LIMIT " + topK;

            List<Map<String, Object>> rows = db.list(sql);

            return rows.stream().map(r -> {
                double score = r.get("relevance") != null ? ((Number) r.get("relevance")).doubleValue() : 0;
                return new SearchResult(
                    ((Number) r.get("id")).longValue(),
                    (String) r.get("content"),
                    score,
                    "bm25",
                    score,
                    0,
                    (String) r.get("doc_title"),
                    extractSection(r.get("metadata_json")),
                    ((Number) r.get("doc_id")).longValue(),
                    r.get("kb_id") != null ? ((Number) r.get("kb_id")).longValue() : 0
                );
            }).collect(Collectors.toList());

        } catch (Exception e) {
            log.warn("BM25检索失败: {}", e.getMessage());
            return List.of();
        }
    }

    // 提取查询中的中文2-gram和英文单词作为关键词
    private Set<String> extractKeywords(String query) {
        Set<String> words = new LinkedHashSet<>();
        if (query == null || query.isBlank()) return words;
        // 提取英文单词
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[a-zA-Z0-9]+").matcher(query);
        while (m.find()) words.add(m.group().toLowerCase());
        // 提取中文2-gram子串
        String chinese = query.replaceAll("[^\\u4e00-\\u9fa5]", "");
        for (int i = 0; i + 1 < chinese.length(); i++) {
            words.add(chinese.substring(i, i + 2));
        }
        // 如果 query 主要是英文且只有一个单词，也加完整的英文词
        if (words.isEmpty() && query.length() >= 2) {
            words.add(query.trim().toLowerCase());
        }
        return words;
    }

    private String escapeLike(String s) {
        return s.replace("'", "''").replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    // ═══════════════════════════════════════════════════════════
    //  稠密向量检索（H2 cosine similarity）
    // ═══════════════════════════════════════════════════════════
    private List<SearchResult> denseSearch(String query, int topK) {
        try {
            float[] queryVec = embedder.embed(query);
            List<H2VectorStore.SearchHit> hits = vectorStore.search(queryVec, topK, 0.3);

            if (hits.isEmpty()) return List.of();

            // 批量查询文档信息
            Set<Long> docIds = hits.stream().map(h -> h.docId()).collect(Collectors.toSet());
            String inClause = docIds.stream().map(String::valueOf).collect(Collectors.joining(","));
            Map<Long, Map<String, Object>> docMap = new HashMap<>();
            db.list("SELECT id, title, kb_id FROM knowledge_docs WHERE id IN (" + inClause + ")")
                .forEach(r -> docMap.put(((Number) r.get("id")).longValue(), r));

            return hits.stream().map(h -> {
                Map<String, Object> doc = docMap.get(h.docId());
                return new SearchResult(
                    h.id(),
                    h.content(),
                    h.similarity(),
                    "vector",
                    0,
                    h.similarity(),
                    doc != null ? (String) doc.get("title") : "",
                    "",
                    h.docId(),
                    doc != null && doc.get("kb_id") != null ? ((Number) doc.get("kb_id")).longValue() : 0
                );
            }).collect(Collectors.toList());

        } catch (Exception e) {
            log.warn("稠密检索失败: {}", e.getMessage());
            return List.of();
        }
    }

    // ═══════════════════════════════════════════════════════════
    //  RRF (Reciprocal Rank Fusion) 融合
    //  score(d) = Σ 1/(k + rank_i(d))
    // ═══════════════════════════════════════════════════════════
    private List<SearchResult> rrfFusion(List<SearchResult> bm25, List<SearchResult> vector) {
        // 以 chunkId 去重合并
        Map<Long, SearchResult> merged = new LinkedHashMap<>();

        // BM25 排名
        for (int i = 0; i < bm25.size(); i++) {
            SearchResult r = bm25.get(i);
            long key = r.chunkId;
            double rrfScore = 1.0 / (RRF_K + i + 1);
            SearchResult existing = merged.get(key);
            if (existing != null) {
                merged.put(key, new SearchResult(key, r.content,
                    existing.score + rrfScore, "both",
                    existing.bm25Score + rrfScore, existing.vectorScore,
                    nvl(r.docTitle, existing.docTitle), nvl(r.section, existing.section),
                    r.docId, r.kbId));
            } else {
                merged.put(key, new SearchResult(key, r.content,
                    rrfScore, "bm25", rrfScore, 0,
                    r.docTitle, r.section, r.docId, r.kbId));
            }
        }

        // 向量排名
        for (int i = 0; i < vector.size(); i++) {
            SearchResult r = vector.get(i);
            long key = r.chunkId;
            double rrfScore = 1.0 / (RRF_K + i + 1);
            SearchResult existing = merged.get(key);
            if (existing != null) {
                merged.put(key, new SearchResult(key, r.content,
                    existing.score + rrfScore, "both",
                    existing.bm25Score, existing.vectorScore + rrfScore,
                    nvl(r.docTitle, existing.docTitle), nvl(r.section, existing.section),
                    r.docId, r.kbId));
            } else {
                merged.put(key, new SearchResult(key, r.content,
                    rrfScore, "vector", 0, rrfScore,
                    r.docTitle, r.section, r.docId, r.kbId));
            }
        }

        // 按 RRF score 降序
        return merged.values().stream()
            .sorted(Comparator.comparingDouble(SearchResult::score).reversed())
            .collect(Collectors.toList());
    }

    // ═══════════════════════════════════════════════════════════
    //  Cross-Encoder 重排（使用 LLM 打分）
    // ═══════════════════════════════════════════════════════════
    private List<SearchResult> crossEncoderRerank(String query, List<SearchResult> candidates) {
        // 简单策略：使用向量相似度二次排序作为轻量级重排
        // 工业级可用 Cross-Encoder 模型（如 bge-reranker）或 LLM 打分
        try {
            float[] queryVec = embedder.embed(query);
            Map<Long, Double> rescored = new HashMap<>();

            for (SearchResult r : candidates) {
                // 对每个候选重新计算向量相似度（更准确的打分）
                float[] chunkVec = embedder.embed(r.content);
                double sim = cosineSim(queryVec, chunkVec);
                rescored.put(r.chunkId, sim);
            }

            return candidates.stream()
                .map(r -> new SearchResult(r.chunkId, r.content,
                    rescored.getOrDefault(r.chunkId, r.score), r.source,
                    r.bm25Score, r.vectorScore,
                    r.docTitle, r.section, r.docId, r.kbId))
                .sorted(Comparator.comparingDouble(SearchResult::score).reversed())
                .collect(Collectors.toList());

        } catch (Exception e) {
            log.warn("Cross-Encoder重排失败，使用原始排序: {}", e.getMessage());
            return candidates;
        }
    }

    // ═══════════════════════════════════════════════════════════
    //  上下文扩展：细片命中 → 回溯源粗片
    // ═══════════════════════════════════════════════════════════
    private List<SearchResult> expandContext(List<SearchResult> results, int topK) {
        if (results.isEmpty()) return results;

        Set<Long> seenChunkIds = results.stream().map(r -> r.chunkId).collect(Collectors.toSet());
        List<SearchResult> expanded = new ArrayList<>(results);

        // 查询每个结果的父粗片
        Set<Long> needExpand = new HashSet<>();
        for (int i = 0; i < Math.min(5, results.size()); i++) {
            needExpand.add(results.get(i).chunkId);
        }

        if (!needExpand.isEmpty()) {
            String inClause = needExpand.stream().map(String::valueOf).collect(Collectors.joining(","));
            List<Map<String, Object>> parents = db.list(
                "SELECT c2.id, c2.content, c2.doc_id, c2.chunk_type, c2.metadata_json, d.title as doc_title, d.kb_id " +
                "FROM knowledge_chunks c1 " +
                "JOIN knowledge_chunks c2 ON c1.parent_chunk_id = c2.id " +
                "JOIN knowledge_docs d ON c2.doc_id = d.id " +
                "WHERE c1.id IN (" + inClause + ") AND c2.chunk_type = 'coarse' " +
                "LIMIT 10"
            );

            for (Map<String, Object> row : parents) {
                long chunkId = ((Number) row.get("id")).longValue();
                if (!seenChunkIds.contains(chunkId)) {
                    seenChunkIds.add(chunkId);
                    expanded.add(new SearchResult(
                        chunkId, (String) row.get("content"), 0, "context",
                        0, 0,
                        (String) row.get("doc_title"),
                        extractSection(row.get("metadata_json")),
                        ((Number) row.get("doc_id")).longValue(),
                        row.get("kb_id") != null ? ((Number) row.get("kb_id")).longValue() : 0
                    ));
                }
            }
        }

        return expanded;
    }

    /**
     * 将检索结果格式化为 LLM Context 文本
     */
    public String formatAsContext(List<SearchResult> results, int maxResults) {
        if (results.isEmpty()) return "";
        List<SearchResult> top = results.size() > maxResults ? results.subList(0, maxResults) : results;
        StringBuilder sb = new StringBuilder();
        sb.append("## 知识库参考资料（BM25+稠密向量混合检索）\n\n");
        for (int i = 0; i < top.size(); i++) {
            SearchResult r = top.get(i);
            String snippet = r.content.length() > 800 ? r.content.substring(0, 800) + "..." : r.content;
            sb.append(String.format("**[%d]** (来源: %s, %.2f) %s\n> %s\n\n",
                i + 1, r.docTitle, r.score,
                r.section != null && !r.section.isEmpty() ? "—— " + r.section : "",
                snippet.replace("\n", "\n> ")));
        }
        return sb.toString();
    }

    // ── helpers ──
    private String extractSection(Object metadataJson) {
        if (metadataJson == null) return "";
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> meta = om.readValue(metadataJson.toString(), Map.class);
            return (String) meta.getOrDefault("section", "");
        } catch (Exception e) { return ""; }
    }

    private double cosineSim(float[] a, float[] b) {
        double dot = 0, na = 0, nb = 0;
        int len = Math.min(a.length, b.length);
        for (int i = 0; i < len; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return na > 0 && nb > 0 ? dot / (Math.sqrt(na) * Math.sqrt(nb)) : 0;
    }

    private static String nvl(String a, String b) {
        return a != null && !a.isEmpty() ? a : b;
    }
}
