package com.osagent.backend.agent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 H2 嵌入式数据库的轻量向量存储（替代 SQLite，兼容龙芯等非 x86 架构）。
 * 每个 chunk 存储其文本内容和浮点向量，检索时计算余弦相似度。
 */
@Component
public class H2VectorStore {

    private static final Logger log = LoggerFactory.getLogger(H2VectorStore.class);

    @Value("${app.vector.db-path:data/h2vectors}")
    private String dbPath;

    @Value("${app.embedding.dimension:256}")
    private int vectorDim;

    private Connection conn;
    // 内存缓存：加速热门查询
    private final Map<Long, CachedVector> cache = new ConcurrentHashMap<>();
    private static final int MAX_CACHE = 5000;

    // ==================== 生命周期 ====================

    @PostConstruct
    public void init() {
        try {
            // 确保目录存在
            File dbFile = new File(dbPath).getAbsoluteFile();
            File parent = dbFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();

            // H2 文件模式：必须使用绝对路径，数据文件为 <path>.mv.db
            String jdbcUrl = "jdbc:h2:file:" + dbFile.getAbsolutePath() + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
            conn = DriverManager.getConnection(jdbcUrl);
            try (Statement stmt = conn.createStatement()) {
                // 延迟写入优化性能
                stmt.execute("SET WRITE_DELAY 100");
                stmt.execute("""
                    CREATE TABLE IF NOT EXISTS vectors (
                        id BIGINT AUTO_INCREMENT PRIMARY KEY,
                        doc_id BIGINT NOT NULL,
                        kb_id BIGINT,
                        chunk_no INT NOT NULL,
                        content VARCHAR(2000) NOT NULL,
                        vector BLOB NOT NULL,
                        metadata VARCHAR(1024),
                        created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                    )
                """);
                stmt.execute("CREATE INDEX IF NOT EXISTS idx_vectors_doc ON vectors(doc_id)");
                stmt.execute("CREATE INDEX IF NOT EXISTS idx_vectors_kb ON vectors(kb_id)");
                stmt.execute("CREATE INDEX IF NOT EXISTS idx_vectors_created ON vectors(created_at)");
            }
            log.info("H2向量存储初始化完成: {} (维度={})", dbFile.getAbsolutePath() + ".mv.db", vectorDim);
        } catch (Exception e) {
            log.error("H2向量存储初始化失败: {}", e.getMessage(), e);
        }
    }

    @PreDestroy
    public void close() {
        try { if (conn != null && !conn.isClosed()) conn.close(); } catch (Exception ignored) {}
    }

    // ==================== 向量 CRUD ====================

    /** 插入一个向量化分块 */
    public long insert(long docId, Long kbId, int chunkNo, String content, float[] vector, String metadata) {
        byte[] blob = toBytes(vector);
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO vectors(doc_id, kb_id, chunk_no, content, vector, metadata) VALUES(?,?,?,?,?,?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, docId);
            if (kbId != null) ps.setLong(2, kbId); else ps.setNull(2, Types.BIGINT);
            ps.setInt(3, chunkNo);
            ps.setString(4, truncate(content, 2000));
            ps.setBytes(5, blob);
            ps.setString(6, metadata);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                if (rs.next()) return rs.getLong(1);
            }
        } catch (Exception e) {
            log.warn("向量插入失败 docId={}: {}", docId, e.getMessage());
        }
        return -1;
    }

    /** 批量插入 */
    public int insertBatch(List<VectorChunk> chunks) {
        if (chunks.isEmpty()) return 0;
        int count = 0;
        try {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO vectors(doc_id, kb_id, chunk_no, content, vector, metadata) VALUES(?,?,?,?,?,?)")) {
                for (VectorChunk c : chunks) {
                    ps.setLong(1, c.docId);
                    if (c.kbId != null) ps.setLong(2, c.kbId); else ps.setNull(2, Types.BIGINT);
                    ps.setInt(3, c.chunkNo);
                    ps.setString(4, truncate(c.content, 2000));
                    ps.setBytes(5, toBytes(c.vector));
                    ps.setString(6, c.metadata);
                    ps.addBatch();
                    count++;
                }
                ps.executeBatch();
            }
            conn.commit();
            conn.setAutoCommit(true);
            log.debug("批量插入 {} 条向量", count);
        } catch (Exception e) {
            log.warn("批量向量插入失败: {}", e.getMessage());
            try { conn.rollback(); conn.setAutoCommit(true); } catch (Exception ignored) {}
        }
        return count;
    }

    /** 删除文档的所有向量 */
    public int deleteByDocId(long docId) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM vectors WHERE doc_id=?")) {
            ps.setLong(1, docId);
            int n = ps.executeUpdate();
            cache.keySet().removeIf(k -> {
                CachedVector cv = cache.get(k);
                return cv != null && cv.docId == docId;
            });
            return n;
        } catch (Exception e) {
            log.warn("删除向量失败 docId={}: {}", docId, e.getMessage());
            return 0;
        }
    }

    /** 删除知识库的所有向量 */
    public int deleteByKbId(long kbId) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM vectors WHERE kb_id=?")) {
            ps.setLong(1, kbId);
            return ps.executeUpdate();
        } catch (Exception e) {
            log.warn("删除向量失败 kbId={}: {}", kbId, e.getMessage());
            return 0;
        }
    }

    /** 获取知识库的向量数 */
    public int countByKbId(long kbId) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM vectors WHERE kb_id=?")) {
            ps.setLong(1, kbId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (Exception e) { return 0; }
    }

    /** 获取文档的向量数 */
    public int countByDocId(long docId) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM vectors WHERE doc_id=?")) {
            ps.setLong(1, docId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (Exception e) { return 0; }
    }

    // ==================== 语义检索 ====================

    /**
     * 余弦相似度检索 - 全量扫描 + TopK。
     * 对于 < 10万条数据足够快。
     */
    public List<SearchHit> search(float[] queryVec, int topK, double minSimilarity) {
        List<SearchHit> results = new ArrayList<>();
        if (queryVec == null) return results;

        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT id, doc_id, kb_id, chunk_no, content, vector, metadata FROM vectors ORDER BY created_at DESC")) {

            PriorityQueue<SearchHit> heap = new PriorityQueue<>(
                Comparator.comparingDouble(SearchHit::similarity));

            while (rs.next()) {
                long id = rs.getLong("id");
                byte[] blob = rs.getBytes("vector");
                if (blob == null) continue;
                float[] vec = fromBytes(blob);
                double sim = cosineSimilarity(queryVec, vec);
                if (sim < minSimilarity) continue;

                SearchHit hit = new SearchHit(
                    id, rs.getLong("doc_id"), rs.getLong("kb_id"),
                    rs.getInt("chunk_no"),
                    rs.getString("content"),
                    rs.getString("metadata"), sim
                );
                heap.offer(hit);
                if (heap.size() > topK) heap.poll();
            }

            results.addAll(heap);
            results.sort((a, b) -> Double.compare(b.similarity, a.similarity));

        } catch (Exception e) {
            log.warn("向量检索失败: {}", e.getMessage());
        }
        return results;
    }

    /** 便捷方法：按知识库范围检索 */
    public List<SearchHit> searchInKb(float[] queryVec, Long kbId, int topK, double minSimilarity) {
        if (kbId == null) return search(queryVec, topK, minSimilarity);
        List<SearchHit> results = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id, doc_id, kb_id, chunk_no, content, vector, metadata FROM vectors WHERE kb_id=? ORDER BY created_at DESC")) {
            ps.setLong(1, kbId);
            try (ResultSet rs = ps.executeQuery()) {
                PriorityQueue<SearchHit> heap = new PriorityQueue<>(
                    Comparator.comparingDouble(SearchHit::similarity));
                while (rs.next()) {
                    byte[] blob = rs.getBytes("vector");
                    if (blob == null) continue;
                    float[] vec = fromBytes(blob);
                    double sim = cosineSimilarity(queryVec, vec);
                    if (sim < minSimilarity) continue;
                    SearchHit hit = new SearchHit(
                        rs.getLong("id"), rs.getLong("doc_id"), rs.getLong("kb_id"),
                        rs.getInt("chunk_no"), rs.getString("content"),
                        rs.getString("metadata"), sim
                    );
                    heap.offer(hit);
                    if (heap.size() > topK) heap.poll();
                }
                results.addAll(heap);
                results.sort((a, b) -> Double.compare(b.similarity, a.similarity));
            }
        } catch (Exception e) {
            log.warn("知识库向量检索失败 kbId={}: {}", kbId, e.getMessage());
        }
        return results;
    }

    // ==================== 统计 ====================

    public Map<String, Object> stats() {
        try (Statement stmt = conn.createStatement()) {
            ResultSet rs = stmt.executeQuery("SELECT COUNT(*) as total, COUNT(DISTINCT doc_id) as docs, COUNT(DISTINCT kb_id) as kbs FROM vectors");
            if (rs.next()) {
                return Map.of("totalVectors", rs.getLong("total"),
                    "totalDocs", rs.getLong("docs"),
                    "totalKbs", rs.getLong("kbs"));
            }
        } catch (Exception ignored) {}
        return Map.of("totalVectors", 0L, "totalDocs", 0L, "totalKbs", 0L);
    }

    // ==================== 工具方法 ====================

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

    private static String truncate(String s, int max) {
        return s != null && s.length() > max ? s.substring(0, max) : s;
    }

    // ==================== 数据类 ====================

    public record VectorChunk(long docId, Long kbId, int chunkNo, String content, float[] vector, String metadata) {
        public VectorChunk(long docId, Long kbId, int chunkNo, String content, float[] vector) {
            this(docId, kbId, chunkNo, content, vector, null);
        }
    }

    public record SearchHit(long id, long docId, long kbId, int chunkNo,
                            String content, String metadata, double similarity) {}

    private static class CachedVector {
        final long docId;
        final float[] vector;
        CachedVector(long docId, float[] vector) { this.docId = docId; this.vector = vector; }
    }
}
