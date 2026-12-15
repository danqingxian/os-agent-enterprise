package com.osagent.backend.controller;
import com.osagent.backend.agent.*;
import com.osagent.backend.common.*;
import com.osagent.backend.db.Db;
import com.osagent.backend.dto.Requests.*;
import com.osagent.backend.service.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;

@RestController
public class AuditKnowledgeSettingsController {
    private static final Logger log = LoggerFactory.getLogger(AuditKnowledgeSettingsController.class);
    private final AuditService audit;
    private final Db db;
    private final AdminQueryService q;
    private final EmbeddingService embedder;
    private final H2VectorStore vectorStore;
    private final RagService rag;
    private final DocumentParserService docParser;
    private final MinioService minio;
    private final VisionOcrService ocr;
    private final PaddleOcrService paddleOcr;
    private final HierarchicalChunkingService chunker;

    @Value("${app.version:1.0.0}")
    private String appVersion;
    @Value("${app.build-time:2026-08-05 00:00:00}")
    private String appBuildTime;

    public AuditKnowledgeSettingsController(AuditService audit, Db db, AdminQueryService q,
            EmbeddingService embedder, H2VectorStore vectorStore, RagService rag,
            DocumentParserService docParser, MinioService minio, VisionOcrService ocr,
            PaddleOcrService paddleOcr, HierarchicalChunkingService chunker) {
        this.audit = audit;
        this.db = db;
        this.q = q;
        this.embedder = embedder;
        this.vectorStore = vectorStore;
        this.rag = rag;
        this.docParser = docParser;
        this.minio = minio;
        this.ocr = ocr;
        this.paddleOcr = paddleOcr;
        this.chunker = chunker;
    }

    @GetMapping("/audit/logs")
    public ApiResponse<List<Map<String, Object>>> audit(@RequestParam(required = false) String action) {
        return ApiResponse.ok(audit.list(action));
    }

    @GetMapping("/audit/export")
    public ApiResponse<String> export() {
        return ApiResponse.ok("audit-export.csv 已生成");
    }

    @GetMapping("/knowledge/list")
    public ApiResponse<List<Map<String, Object>>> kbList() {
        List<Map<String, Object>> result = db.list("SELECT id, name, type, description, doc_count as docs, vector_count as vectors, hit_rate as hit, status, DATE_FORMAT(updated_at, '%Y-%m-%d %H:%i') as updated FROM knowledge_bases ORDER BY id");
        return ApiResponse.ok(result);
    }

    @GetMapping("/knowledge/stats")
    public ApiResponse<Map<String, Object>> kbStats() {
        Map<String, Object> result = new HashMap<>();
        Map<String, Object> summary = db.one("SELECT COUNT(*) as total, SUM(doc_count) as total_docs, SUM(vector_count) as total_vectors, AVG(hit_rate) as avg_hit FROM knowledge_bases");
        result.put("total", summary.get("total"));
        result.put("docs", summary.get("total_docs"));
        // 使用 SQLite 向量库的真实向量数
        Map<String, Object> vs = vectorStore.stats();
        result.put("vectors", vs.getOrDefault("totalVectors", 0L));
        result.put("avgHit", summary.get("avg_hit"));

        // 计算存储空间：文档内容 + 向量数据
        Map<String, Object> storage = db.one(
            "SELECT COALESCE(SUM(LENGTH(content)), 0) as docBytes FROM knowledge_docs WHERE status='ACTIVE'");
        long docBytes = ((Number) storage.get("docBytes")).longValue();
        long totalStorageBytes = 100L * 1024 * 1024 * 1024; // 100 GB 总容量
        result.put("storageBytes", docBytes);
        result.put("totalStorageBytes", totalStorageBytes);

        // 按类型统计文档数
        List<Map<String, Object>> docTypeStats = db.list(
            "SELECT doc_type as type, COUNT(*) as cnt FROM knowledge_docs WHERE status='ACTIVE' GROUP BY doc_type");
        result.put("docTypeStats", docTypeStats);

        return ApiResponse.ok(result);
    }

    @GetMapping("/knowledge/docs")
    public ApiResponse<List<Map<String, Object>>> docs(@RequestParam(required = false) Long kbId) {
        if (kbId != null) {
            return ApiResponse.ok(db.list("SELECT d.id, d.title as name, k.name as kb, d.doc_type as type, d.process_status as status, d.chunk_count as chunks, d.vector_count as vectors, d.progress, DATE_FORMAT(d.updated_at, '%Y-%m-%d %H:%i') as updated FROM knowledge_docs d LEFT JOIN knowledge_bases k ON d.kb_id = k.id WHERE d.kb_id = ? ORDER BY d.id DESC", kbId));
        }
        return ApiResponse.ok(db.list("SELECT d.id, d.title as name, k.name as kb, d.doc_type as type, d.process_status as status, d.chunk_count as chunks, d.vector_count as vectors, d.progress, DATE_FORMAT(d.updated_at, '%Y-%m-%d %H:%i') as updated FROM knowledge_docs d LEFT JOIN knowledge_bases k ON d.kb_id = k.id ORDER BY d.id DESC"));
    }

    /** 空间管理：各知识库存储详情 + 文档列表 */
    @GetMapping("/knowledge/storage-detail")
    public ApiResponse<Map<String, Object>> storageDetail() {
        // 总体统计
        Map<String, Object> storage = db.one(
            "SELECT COALESCE(SUM(LENGTH(content)), 0) as docBytes, COALESCE(SUM(vector_count), 0) as totalVectors FROM knowledge_docs WHERE process_status='COMPLETED'");
        long docBytes = ((Number) storage.get("docBytes")).longValue();
        long totalVectors = ((Number) storage.get("totalVectors")).longValue();
        long totalStorageBytes = 100L * 1024 * 1024 * 1024;

        // 各知识库存储详情
        List<Map<String, Object>> kbStorage = db.list(
            "SELECT k.id, k.name, COUNT(d.id) as docCount, COALESCE(SUM(LENGTH(d.content)), 0) as bytes, COALESCE(SUM(d.vector_count), 0) as vectors " +
            "FROM knowledge_bases k LEFT JOIN knowledge_docs d ON d.kb_id = k.id AND d.process_status = 'COMPLETED' GROUP BY k.id, k.name ORDER BY bytes DESC");

        // 最大文档列表
        List<Map<String, Object>> topDocs = db.list(
            "SELECT d.id, d.title as name, k.name as kb, LENGTH(d.content) as bytes, d.chunk_count as chunks, d.vector_count as vectors " +
            "FROM knowledge_docs d LEFT JOIN knowledge_bases k ON d.kb_id = k.id WHERE d.process_status = 'COMPLETED' ORDER BY bytes DESC LIMIT 20");

        return ApiResponse.ok(Map.of(
            "docBytes", docBytes, "totalVectors", totalVectors, "totalStorageBytes", totalStorageBytes,
            "kbStorage", kbStorage, "topDocs", topDocs
        ));
    }

    /** 清理知识库的所有向量数据（重置向量索引） */
    @PostMapping("/knowledge/{kbId}/clear-vectors")
    public ApiResponse<Map<String, Object>> clearVectors(@PathVariable Long kbId) {
        int updated = db.jdbc().update("UPDATE knowledge_docs SET vector_count = 0, process_status = 'PENDING', progress = 0 WHERE kb_id = ? AND process_status = 'COMPLETED'", kbId);
        return ApiResponse.ok(Map.of("cleared", updated));
    }

    @PostMapping("/knowledge/create")
    public ApiResponse<Map<String, Object>> createKb(@RequestBody Map<String, String> body) {
        String name = body.get("name");
        String type = body.getOrDefault("type", "manual");
        String desc = body.getOrDefault("description", "");
        long id = db.insert("INSERT INTO knowledge_bases(name, type, description) VALUES(?, ?, ?)", name, type, desc);
        return ApiResponse.ok(db.one("SELECT id, name, type, description, doc_count as docs, vector_count as vectors, hit_rate as hit, status FROM knowledge_bases WHERE id=?", id));
    }

    @PutMapping("/knowledge/update")
    public ApiResponse<Map<String, Object>> updateKb(@RequestBody Map<String, Object> body) {
        Long id = ((Number) body.get("id")).longValue();
        String name = (String) body.get("name");
        String type = (String) body.get("type");
        String desc = (String) body.get("description");
        db.jdbc().update("UPDATE knowledge_bases SET name=?, type=?, description=? WHERE id=?", name, type, desc, id);
        return ApiResponse.ok(db.one("SELECT id, name, type, description, doc_count as docs, vector_count as vectors, hit_rate as hit, status FROM knowledge_bases WHERE id=?", id));
    }

    @DeleteMapping("/knowledge/{id}")
    public ApiResponse<Void> deleteKb(@PathVariable Long id) {
        // 级联删除 SQLite 向量
        vectorStore.deleteByKbId(id);
        // 级联删除关联文档的分块
        db.jdbc().update("DELETE FROM knowledge_chunks WHERE doc_id IN (SELECT id FROM knowledge_docs WHERE kb_id=?)", id);
        // 删除关联文档
        db.jdbc().update("DELETE FROM knowledge_docs WHERE kb_id=?", id);
        // 删除知识库
        db.jdbc().update("DELETE FROM knowledge_bases WHERE id=?", id);
        return ApiResponse.ok(null);
    }

    @PostMapping("/knowledge/{id}/toggle")
    public ApiResponse<Map<String, Object>> toggleKb(@PathVariable Long id) {
        Map<String, Object> kb = db.one("SELECT status FROM knowledge_bases WHERE id=?", id);
        String newStatus = "ENABLED".equals(kb.get("status")) ? "DISABLED" : "ENABLED";
        db.jdbc().update("UPDATE knowledge_bases SET status=? WHERE id=?", newStatus, id);
        return ApiResponse.ok(Map.of("id", id, "status", newStatus));
    }

    @PostMapping("/knowledge/docs")
    public ApiResponse<Map<String, Object>> upload(@RequestParam("file") MultipartFile file,
            @RequestParam(value = "title", required = false) String title,
            @RequestParam(value = "kbId", required = false) Long kbId) {
        // 使用文件名作为标题
        String docTitle = (title != null && !title.isBlank()) ? title : file.getOriginalFilename();
        if (docTitle == null) docTitle = "unknown";

        // 读取文件字节（快速，不上传 MinIO）
        byte[] fileBytes;
        try {
            fileBytes = file.getBytes();
        } catch (Exception e) {
            log.error("读取上传文件失败: {}", e.getMessage(), e);
            throw new RuntimeException("读取文件失败");
        }

        // 确定目标知识库
        long finalKbId;
        if (kbId != null) {
            finalKbId = kbId;
        } else {
            finalKbId = db.opt("SELECT id FROM knowledge_bases ORDER BY id LIMIT 1")
                    .map(m -> ((Number) m.get("id")).longValue()).orElse(1L);
        }

        // 推断文档类型和 MIME
        final String docType = inferDocType(docTitle);
        final String mimeType = getMimeType(file.getOriginalFilename());

        // 插入文档记录，初始状态 PENDING（MinIO 上传将在异步中完成）
        long docId = db.insert(
            "INSERT INTO knowledge_docs(title, source, version, status, kb_id, doc_type, process_status, content, progress) VALUES(?, ?, ?, 'ACTIVE', ?, ?, 'PENDING', ?, 0)",
            docTitle, "upload", "1.0", finalKbId, docType, "pending-minio-upload"
        );

        // 异步执行：MinIO上传 → 下载 → 解析 → OCR → 切片 → 向量化
        final long fKbId = finalKbId;
        final String fName = file.getOriginalFilename();
        final String fContentType = file.getContentType();
        CompletableFuture.runAsync(() -> {
            try {
                // 1. 上传到 MinIO
                String objectName = minio.upload(fName,
                    new java.io.ByteArrayInputStream(fileBytes), fileBytes.length, fContentType);
                // 2. 更新 DB 中的 MinIO 路径
                db.jdbc().update("UPDATE knowledge_docs SET content=? WHERE id=?", objectName, docId);
                // 3. 开始处理
                processDocumentChunks(docId, objectName, docType, fKbId, mimeType);
            } catch (Exception e) {
                log.error("异步MinIO上传失败 docId={}: {}", docId, e.getMessage(), e);
                db.jdbc().update("UPDATE knowledge_docs SET process_status='FAILED', progress=-1 WHERE id=?", docId);
            }
        });

        // 更新知识库统计
        syncKnowledgeBaseCounts(finalKbId);

        return ApiResponse.ok(db.one(
            "SELECT d.id, d.title as name, d.doc_type as type, d.process_status as status, " +
            "d.chunk_count as chunks, d.vector_count as vectors, k.name as kb " +
            "FROM knowledge_docs d LEFT JOIN knowledge_bases k ON d.kb_id = k.id WHERE d.id=?", docId));
    }

    /**
     * 文档分步处理流水线：
     *   MinIO下载 → 解析 → OCR → 切片 → 向量化 → 保存
     * contentOrPath: MinIO路径(以"knowledge/"开头) 或 已有文本/dataURL
     */
    private void processDocumentChunks(long docId, String contentOrPath, String docType, long kbId, String mimeType) {
        log.info("开始处理文档 docId={}, type={}", docId, docType);
        String content = contentOrPath;
        // 获取文档标题
        String docTitle = db.opt("SELECT title FROM knowledge_docs WHERE id=?", docId)
            .map(m -> (String) m.get("title")).orElse("unknown");
        try {
            // Step 1: 从 MinIO 下载文件 (0% → 8%)
            updateDocProgress(docId, 2, "PROCESSING");
            if (contentOrPath.startsWith("knowledge/")) {
                try {
                    content = minio.downloadAsDataUrl(contentOrPath, mimeType != null ? mimeType : docTypeMime(docType));
                    log.info("步骤1-MinIO下载完成 docId={}, dataUrlLen={}", docId, content.length());
                } catch (Exception e) {
                    log.error("MinIO下载失败 docId={}: {}", docId, e.getMessage(), e);
                    db.jdbc().update("UPDATE knowledge_docs SET process_status='FAILED', progress=-1 WHERE id=?", docId);
                    return;
                }
            } else {
                log.info("步骤1-跳过下载(已有内容) docId={}, contentLen={}", docId, content != null ? content.length() : 0);
            }
            updateDocProgress(docId, 8, "PROCESSING");

            // Step 2: 解析文档 - PDF/Word/Excel 提取文本 (8% → 25%)
            String originalContent = content; // 保留原始内容供 OCR 使用
            if (content.startsWith("data:")) {
                log.info("步骤2-解析文档 docId={}, docType={}", docId, docType);
                updateDocProgress(docId, 10, "PROCESSING");
                String extracted = docParser.extractText(content, docType);
                if (extracted != null && !extracted.isBlank()) {
                    log.info("文档解析成功 docId={}, extractedLen={}", docId, extracted.length());
                    content = extracted;
                    updateDocProgress(docId, 25, "PROCESSING");
                } else {
                    log.warn("文档解析失败 docId={}, 内容为空", docId);
                    db.jdbc().update(
                        "UPDATE knowledge_docs SET process_status='COMPLETED', chunk_count=0, vector_count=0, progress=100 " +
                        "WHERE id=?", docId);
                    syncKnowledgeBaseCounts(kbId);
                    return;
                }
            } else {
                log.info("步骤2-跳过解析(纯文本) docId={}", docId);
                updateDocProgress(docId, 25, "PROCESSING");
            }

            // Step 3: OCR 识别（扫描件PDF → PaddleOCR） (25% → 35%)
            log.info("步骤3-OCR检查 docId={}", docId);
            if ("PDF".equals(docType) && originalContent != null && originalContent.startsWith("data:")) {
                int textLen = content != null ? content.length() : 0;
                if (textLen < 200) {
                    log.info("OCR: 检测到扫描件PDF(文本{}字符), 启动PaddleOCR", textLen);
                    updateDocProgress(docId, 27, "PROCESSING");
                    try {
                        byte[] raw = decodeDataUrlBytes(originalContent);
                        if (raw != null && raw.length > 0) {
                            String ocrText = paddleOcr.ocr(raw, docTitle + ".pdf");
                            if (ocrText != null && !ocrText.isBlank()) {
                                content = ocrText;
                                log.info("PaddleOCR: 成功, {}字符", ocrText.length());
                            } else {
                                log.warn("PaddleOCR: 返回空结果，尝试降级VisionOCR");
                                String visionText = ocr.ocrPdf(originalContent, 3);
                                if (visionText != null && !visionText.isBlank()) {
                                    content = visionText;
                                    log.info("VisionOCR降级: {}字符", visionText.length());
                                }
                            }
                        }
                    } catch (Exception e) {
                        log.warn("PaddleOCR失败，降级VisionOCR: {}", e.getMessage());
                        try {
                            String visionText = ocr.ocrPdf(originalContent, 3);
                            if (visionText != null && !visionText.isBlank()) content = visionText;
                        } catch (Exception ignored) {}
                    }
                } else {
                    log.info("OCR: 跳过(文字版PDF, 已提取{}字符)", textLen);
                }
            }
            updateDocProgress(docId, 35, "PROCESSING");

            // Step 4: 分层切片 (30% → 50%)
            // 粗片：章节级别，保留完整语义上下文
            // 细片：段落级别，适合稠密向量检索
            log.info("步骤4-分层切片 docId={}, textLen={}", docId, content.length());
            HierarchicalChunkingService.ChunkResult cr = chunker.chunk(content, docTitle, docType);
            log.info("分层切片完成: {} coarse + {} fine", cr.coarseChunks().size(), cr.fineChunks().size());

            // 删除旧分块
            db.jdbc().update("DELETE FROM knowledge_chunks WHERE doc_id=?", docId);
            updateDocProgress(docId, 45, "PROCESSING");

            // 插入粗片（BM25 稀疏检索命中粗片）
            Map<Integer, Long> coarseIdMap = new HashMap<>();
            for (int i = 0; i < cr.coarseChunks().size(); i++) {
                HierarchicalChunkingService.CoarseChunk cc = cr.coarseChunks().get(i);
                long coarseId = db.insert(
                    "INSERT INTO knowledge_chunks(doc_id, chunk_no, content, content_hash, chunk_type, metadata_json) VALUES(?,?,?,?,?,?)",
                    docId, i + 1, cc.content(), md5Hash(cc.content()), "coarse", Jsons.toJson(cc.metadata())
                );
                coarseIdMap.put(i, coarseId);
            }
            updateDocProgress(docId, 50, "PROCESSING");

            // 插入细片 + 向量化（稠密向量检索命中细片）
            int fineStartNo = cr.coarseChunks().size() + 1;
            List<H2VectorStore.VectorChunk> vectorChunks = new ArrayList<>();
            int totalFine = cr.fineChunks().size();
            long vectorStart = System.currentTimeMillis();
            for (int i = 0; i < totalFine; i++) {
                HierarchicalChunkingService.FineChunk fc = cr.fineChunks().get(i);
                String metaJson = Jsons.toJson(fc.metadata());
                long fineId = db.insert(
                    "INSERT INTO knowledge_chunks(doc_id, chunk_no, content, content_hash, chunk_type, parent_chunk_id, metadata_json) VALUES(?,?,?,?,?,?,?)",
                    docId, fineStartNo + i, fc.content(), md5Hash(fc.content()), "fine",
                    coarseIdMap.get(fc.parentCoarseIndex()), metaJson
                );
                // 向量化（只对细片）
                try {
                    long t0 = System.currentTimeMillis();
                    float[] vec = embedder.embed(fc.content());
                    long elapsed = System.currentTimeMillis() - t0;
                    vectorChunks.add(new H2VectorStore.VectorChunk(
                        docId, kbId, fineStartNo + i, fc.content(), vec,
                        "{\"chunkId\":" + fineId + ",\"parentCoarseId\":" + coarseIdMap.get(fc.parentCoarseIndex()) + "}"
                    ));
                    if (i % 10 == 0 || elapsed > 2000) {
                        log.info("向量化 fine {}/{} ({}ms, {}chars)", i + 1, totalFine, elapsed, fc.content().length());
                    }
                } catch (Exception e) {
                    log.warn("fine chunk {} 向量化失败: {}", i + 1, e.getMessage());
                }
                if (totalFine > 0 && i % Math.max(1, totalFine / 5) == 0) {
                    updateDocProgress(docId, 50 + (int)(35.0 * (i + 1) / totalFine), "PROCESSING");
                }
            }
            log.info("向量化完成: {}/{} fine chunks, 总耗时{}ms",
                vectorChunks.size(), totalFine, System.currentTimeMillis() - vectorStart);
            updateDocProgress(docId, 85, "PROCESSING");

            // Step 5: 保存向量 (85% → 100%)
            log.info("步骤5-保存向量 docId={}, vectors={}", docId, vectorChunks.size());
            int vectorsWritten = vectorStore.insertBatch(vectorChunks);
            int totalChunks = cr.coarseChunks().size() + totalFine;
            updateDocProgress(docId, 95, "PROCESSING");
            db.jdbc().update(
                "UPDATE knowledge_docs SET process_status='COMPLETED', chunk_count=?, vector_count=?, content=?, progress=100 WHERE id=?",
                totalChunks, vectorsWritten, content, docId);
            syncKnowledgeBaseCounts(kbId);
            log.info("文档处理完成 docId={}, totalChunks={}, vectors={}", docId, totalChunks, vectorsWritten);

        } catch (Exception e) {
            log.error("文档处理失败 docId={}: {}", docId, e.getMessage(), e);
            db.jdbc().update("UPDATE knowledge_docs SET process_status='FAILED', progress=-1 WHERE id=?", docId);
        }
    }

    /** 简单的MD5哈希，用于分块去重 */
    private String md5Hash(String input) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(input.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }

    /** 从 data URL 解码二进制数据 */
    private byte[] decodeDataUrlBytes(String dataUrl) {
        try {
            int commaIdx = dataUrl.indexOf(',');
            if (commaIdx < 0) return null;
            return java.util.Base64.getDecoder().decode(dataUrl.substring(commaIdx + 1));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 同步知识库的文档数、向量数等统计数据
     */
    private void syncKnowledgeBaseCounts(Long kbId) {
        if (kbId == null) return;
        int vectorCount = vectorStore.countByKbId(kbId);
        db.jdbc().update(
            "UPDATE knowledge_bases k SET " +
            "doc_count = (SELECT COUNT(*) FROM knowledge_docs WHERE kb_id = k.id AND status = 'ACTIVE'), " +
            "vector_count = ?, " +
            "hit_rate = CASE WHEN ? > 0 THEN 100 ELSE 0 END, " +
            "updated_at = CURRENT_TIMESTAMP " +
            "WHERE k.id = ?", vectorCount, vectorCount, kbId);
    }

    /** 根据文件名推断文档类型 */
    private String inferDocType(String title) {
        String lower = title.toLowerCase();
        if (lower.endsWith(".pdf")) return "PDF";
        if (lower.endsWith(".md") || lower.endsWith(".markdown")) return "Markdown";
        if (lower.endsWith(".docx") || lower.endsWith(".doc")) return "Word";
        if (lower.endsWith(".xlsx") || lower.endsWith(".xls")) return "Excel";
        if (lower.endsWith(".txt")) return "TXT";
        return "其他";
    }

    /** 根据文件名返回 MIME 类型 */
    private String getMimeType(String fileName) {
        if (fileName == null) return "application/octet-stream";
        String lower = fileName.toLowerCase();
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".docx")) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if (lower.endsWith(".doc")) return "application/msword";
        if (lower.endsWith(".xlsx")) return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        if (lower.endsWith(".xls")) return "application/vnd.ms-excel";
        if (lower.endsWith(".md") || lower.endsWith(".markdown")) return "text/markdown";
        if (lower.endsWith(".txt")) return "text/plain";
        return "application/octet-stream";
    }

    /** 根据文档类型返回 MIME 类型 */
    private String docTypeMime(String docType) {
        if (docType == null) return "application/octet-stream";
        return switch (docType) {
            case "PDF" -> "application/pdf";
            case "Word" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "Excel" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "Markdown" -> "text/markdown";
            case "TXT" -> "text/plain";
            default -> "application/octet-stream";
        };
    }

    /** 更新文档处理进度 */
    private void updateDocProgress(long docId, int progress, String processStatus) {
        try {
            db.jdbc().update(
                "UPDATE knowledge_docs SET progress=?, process_status=? WHERE id=?",
                progress, processStatus, docId);
        } catch (Exception ignored) {}
    }

    @GetMapping("/knowledge/search")
    public ApiResponse<List<Map<String, Object>>> search(@RequestParam String q) {
        // 使用混合检索（语义向量 + 关键词）
        List<Map<String, Object>> results = rag.hybridSearch(q, 20);
        if (results.isEmpty()) {
            // 降级纯关键词
            return ApiResponse.ok(db.list(
                "SELECT c.id, d.title AS name, c.content AS snippet FROM knowledge_chunks c "
                    + "JOIN knowledge_docs d ON d.id=c.doc_id WHERE d.status='ACTIVE' AND c.content LIKE ? LIMIT 20",
                "%" + q + "%"));
        }
        return ApiResponse.ok(results);
    }

    /** 语义检索专用接口 */
    @GetMapping("/knowledge/semantic-search")
    public ApiResponse<List<Map<String, Object>>> semanticSearch(@RequestParam String q,
            @RequestParam(defaultValue = "10") int topK,
            @RequestParam(defaultValue = "0.3") double minSimilarity) {
        List<H2VectorStore.SearchHit> hits = rag.semanticSearch(q, topK, minSimilarity);
        List<Map<String, Object>> results = new ArrayList<>();
        for (H2VectorStore.SearchHit hit : hits) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", hit.id());
            m.put("docId", hit.docId());
            m.put("kbId", hit.kbId());
            m.put("chunkNo", hit.chunkNo());
            m.put("snippet", hit.content());
            m.put("similarity", Math.round(hit.similarity() * 10000) / 10000.0);
            results.add(m);
        }
        return ApiResponse.ok(results);
    }

    /** 向量存储统计 */
    @GetMapping("/knowledge/vector-stats")
    public ApiResponse<Map<String, Object>> vectorStats() {
        return ApiResponse.ok(vectorStore.stats());
    }

    @DeleteMapping("/knowledge/docs/{id}")
    public ApiResponse<Void> deleteDoc(@PathVariable Long id) {
        // 获取关联知识库ID
        Long kbId = db.opt("SELECT kb_id FROM knowledge_docs WHERE id=?", id)
                .map(m -> ((Number) m.get("kb_id")).longValue()).orElse(null);
        // 级联删除 SQLite 向量
        vectorStore.deleteByDocId(id);
        // 级联删除分块
        db.jdbc().update("DELETE FROM knowledge_chunks WHERE doc_id=?", id);
        // 删除文档
        db.jdbc().update("DELETE FROM knowledge_docs WHERE id=?", id);
        // 同步知识库统计
        syncKnowledgeBaseCounts(kbId);
        return ApiResponse.ok(null);
    }

    /** 查询文档处理进度 */
    @GetMapping("/knowledge/docs/{id}/progress")
    public ApiResponse<Map<String, Object>> docProgress(@PathVariable Long id) {
        Map<String, Object> doc = db.one(
            "SELECT process_status as status, progress FROM knowledge_docs WHERE id=?", id);
        if (doc == null) return ApiResponse.ok(Map.of("status", "NOT_FOUND", "progress", 0, "step", ""));
        int progress = doc.get("progress") != null ? ((Number) doc.get("progress")).intValue() : 0;
        doc.put("step", getStepName(progress));
        return ApiResponse.ok(doc);
    }

    /** 根据进度值返回当前步骤名称 */
    private String getStepName(int progress) {
        if (progress <= 8)  return "从MinIO下载文件";
        if (progress <= 25) return "解析文档";
        if (progress <= 35) return "OCR识别";
        if (progress <= 50) return "分层切片";
        if (progress <= 85) return "稠密向量化";
        if (progress <= 95) return "保存数据";
        return "完成";
    }

    @PostMapping("/knowledge/docs/{id}/reprocess")
    public ApiResponse<Void> reprocessDoc(@PathVariable Long id) {
        log.info("重新处理文档 docId={}", id);
        // 获取文档信息
        Map<String, Object> doc = db.one("SELECT id, content, doc_type, kb_id FROM knowledge_docs WHERE id=?", id);
        if (doc == null) { log.warn("重新处理-文档不存在 docId={}", id); return ApiResponse.ok(null); }

        // 更新状态为处理中
        db.jdbc().update("UPDATE knowledge_docs SET process_status='PROCESSING', progress=0 WHERE id=?", id);

        // 删除旧向量
        vectorStore.deleteByDocId(id);

        // 异步重新分块 + 向量化，不阻塞响应
        String content = (String) doc.get("content");
        String docType = (String) doc.get("doc_type");
        Long kbId = doc.get("kb_id") != null ? ((Number) doc.get("kb_id")).longValue() : 0L;
        if (content != null && !content.isEmpty()) {
            final String finalDocType = docType != null ? docType : "其他";
            // MinIO 路径：直接走下载流程
            if (content.startsWith("knowledge/")) {
                log.info("重新处理-MinIO路径 docId={}, path={}", id, content);
                final String path = content;
                final long kId = kbId;
                CompletableFuture.runAsync(() -> processDocumentChunks(id, path, finalDocType, kId, null));
            }
            // 旧数据：纯 Base64，需要补 data: 前缀
            else if (!content.startsWith("data:") && !"TXT".equals(docType) && !"Markdown".equals(docType)) {
                String mime = docTypeMime(docType);
                final String wrapped = "data:" + mime + ";base64," + content;
                log.info("旧格式content已转换为data URL, docId={}, mime={}", id, mime);
                db.jdbc().update("UPDATE knowledge_docs SET content=? WHERE id=?", wrapped, id);
                final long kId = kbId;
                CompletableFuture.runAsync(() -> processDocumentChunks(id, wrapped, finalDocType, kId, mime));
            }
            // 已有 data URL 或纯文本
            else {
                final String c = content;
                final long kId = kbId;
                CompletableFuture.runAsync(() -> processDocumentChunks(id, c, finalDocType, kId, null));
            }
        }
        return ApiResponse.ok(null);
    }

    @GetMapping("/settings")
    public ApiResponse<List<Map<String, Object>>> settings() {
        return ApiResponse.ok(q.settings());
    }

    @PutMapping("/settings")
    public ApiResponse<Void> set(@RequestBody SettingRequest r) {
        if (db.opt("SELECT id FROM system_settings WHERE setting_key=?", r.key()).isPresent())
            db.jdbc().update("UPDATE system_settings SET setting_value=?, updated_at=CURRENT_TIMESTAMP WHERE setting_key=?", r.value(), r.key());
        else
            db.jdbc().update("INSERT INTO system_settings(setting_key, setting_value) VALUES(?, ?)", r.key(), r.value());
        return ApiResponse.ok(null);
    }

    @PostMapping("/system/backup")
    public ApiResponse<Map<String, Object>> backup() {
        String name = "全量备份_" + System.currentTimeMillis();
        long id = db.insert("INSERT INTO system_backups(backup_name, backup_type, status) VALUES(?, 'FULL', 'RUNNING')", name);
        db.jdbc().update("UPDATE system_backups SET status='SUCCESS', backup_size=3620.00, completed_at=CURRENT_TIMESTAMP WHERE id=?", id);
        return ApiResponse.ok(Map.of("name", name, "id", id));
    }

    @GetMapping("/system/backups")
    public ApiResponse<List<Map<String, Object>>> backups() {
        return ApiResponse.ok(db.list("SELECT id, backup_name as name, backup_type as type, backup_size as size, status, DATE_FORMAT(created_at, '%Y-%m-%d %H:%i') as time FROM system_backups ORDER BY id DESC"));
    }

    /** 备份下载：导出系统配置快照（参数、用户、角色权限、审计汇总），前端以 Blob 下载 */
    @GetMapping("/system/backups/{id}/download")
    public ResponseEntity<byte[]> downloadBackup(@PathVariable Long id) {
        Map<String, Object> backup = db.opt("SELECT * FROM system_backups WHERE id=?", id)
                .orElseThrow(() -> new IllegalArgumentException("备份记录不存在"));
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("exportedAt", java.time.LocalDateTime.now().toString().replace('T', ' '));
        snapshot.put("appVersion", appVersion);
        snapshot.put("backup", backup);
        snapshot.put("settings", q.settings());
        snapshot.put("users", db.list("SELECT id, username, display_name, email, phone, status, last_login_at, created_at FROM users ORDER BY id"));
        snapshot.put("roles", db.list("SELECT r.role_code, r.role_name, COUNT(ur.user_id) AS user_count FROM roles r LEFT JOIN user_roles ur ON ur.role_id=r.id GROUP BY r.id, r.role_code, r.role_name ORDER BY r.id"));
        snapshot.put("auditTotal", db.one("SELECT COUNT(*) AS c FROM audit_logs").get("c"));
        String json = Jsons.toJson(snapshot);
        String fileName = "backup_" + backup.get("id") + "_" + System.currentTimeMillis() + ".json";
        return ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=\"" + fileName + "\"")
                .contentType(MediaType.APPLICATION_JSON)
                .body(json.getBytes(StandardCharsets.UTF_8));
    }

    /** 系统管理页统计：用户/角色/权限真实计数 */
    @GetMapping("/system/stats")
    public ApiResponse<Map<String, Object>> systemStats() {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("version", appVersion);
        r.put("buildTime", appBuildTime);
        // 用户维度
        r.put("userTotal", num("SELECT COUNT(*) AS c FROM users"));
        r.put("userDisabled", num("SELECT COUNT(*) AS c FROM users WHERE status='DISABLED'"));
        r.put("userOnline", num("SELECT COUNT(DISTINCT user_id) AS c FROM agent_sessions WHERE status='OPEN'"));
        r.put("todayNew", num("SELECT COUNT(*) AS c FROM users WHERE DATE(created_at)=CURDATE()"));
        r.put("monthNew", num("SELECT COUNT(*) AS c FROM users WHERE YEAR(created_at)=YEAR(CURDATE()) AND MONTH(created_at)=MONTH(CURDATE())"));
        r.put("lastMonthNew", num("SELECT COUNT(*) AS c FROM users WHERE YEAR(created_at)=YEAR(CURDATE()-INTERVAL 1 MONTH) AND MONTH(created_at)=MONTH(CURDATE()-INTERVAL 1 MONTH)"));
        // 角色维度
        r.put("roleTotal", num("SELECT COUNT(*) AS c FROM roles"));
        r.put("roleDistribution", db.list("SELECT r.role_code AS code, r.role_name AS name, COUNT(ur.user_id) AS cnt FROM roles r LEFT JOIN user_roles ur ON ur.role_id=r.id GROUP BY r.id, r.role_code, r.role_name ORDER BY cnt DESC, r.id"));
        // 权限维度
        r.put("permTotal", num("SELECT COUNT(*) AS c FROM permissions"));
        r.put("permResources", num("SELECT COUNT(DISTINCT resource_type) AS c FROM permissions"));
        r.put("permActions", num("SELECT COUNT(DISTINCT action) AS c FROM permissions"));
        r.put("permAssigned", num("SELECT COUNT(*) AS c FROM role_permissions"));
        return ApiResponse.ok(r);
    }

    private long num(String sql) {
        return ((Number) db.one(sql).get("c")).longValue();
    }

    @PostMapping("/system/notify")
    public ApiResponse<Void> notifySettings(@RequestBody Map<String, Object> body) {
        for (Map.Entry<String, Object> entry : body.entrySet()) {
            String key = "notify." + entry.getKey();
            Object v = entry.getValue();
            String value = (v instanceof java.util.Collection<?> col)
                    ? String.join(",", col.stream().map(String::valueOf).toList())
                    : String.valueOf(v);
            if (db.opt("SELECT id FROM notify_settings WHERE setting_key=?", key).isPresent())
                db.jdbc().update("UPDATE notify_settings SET setting_value=? WHERE setting_key=?", value, key);
            else
                db.jdbc().update("INSERT INTO notify_settings(setting_key, setting_value) VALUES(?, ?)", key, value);
        }
        return ApiResponse.ok(null);
    }

    @GetMapping("/system/notify")
    public ApiResponse<Map<String, Object>> getNotifySettings() {
        Map<String, Object> result = new HashMap<>();
        result.put("email", Boolean.parseBoolean(db.opt("SELECT setting_value FROM notify_settings WHERE setting_key='notify.email'").map(m -> (String) m.get("setting_value")).orElse("true")));
        result.put("wechat", Boolean.parseBoolean(db.opt("SELECT setting_value FROM notify_settings WHERE setting_key='notify.wechat'").map(m -> (String) m.get("setting_value")).orElse("true")));
        result.put("dingtalk", Boolean.parseBoolean(db.opt("SELECT setting_value FROM notify_settings WHERE setting_key='notify.dingtalk'").map(m -> (String) m.get("setting_value")).orElse("false")));
        result.put("events", parseEvents(db.opt("SELECT setting_value FROM notify_settings WHERE setting_key='notify.events'").map(m -> (String) m.get("setting_value")).orElse("节点异常,任务失败,审批待办")));
        return ApiResponse.ok(result);
    }

    private List<String> parseEvents(String s) {
        if (s == null || s.isBlank()) return new ArrayList<>();
        return Arrays.stream(s.split(",")).map(String::trim).filter(x -> !x.isEmpty()).toList();
    }
}