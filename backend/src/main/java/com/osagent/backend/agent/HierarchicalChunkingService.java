package com.osagent.backend.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.regex.*;

/**
 * 工业级分层多粒度切片服务。
 * 
 * 核心设计：
 *   Coarse（粗片）: 按章节/大段分割，保留完整语义上下文，~3000-5000 字符
 *   Fine（细片）:   在粗片内部按段落/句子细分，~500-1000 字符，适合向量化
 *   Metadata:       每片附带页码、章节、文档标题等元数据
 * 
 * 检索时：
 *   稠密向量检索命中 Fine 片 → 向上回溯 Coarse 父片 → 扩展上下文
 *   BM25 检索直接命中 Coarse 或 Fine 片 → 互补召回
 */
@Service
public class HierarchicalChunkingService {
    private static final Logger log = LoggerFactory.getLogger(HierarchicalChunkingService.class);
    private final ObjectMapper om = new ObjectMapper();

    /** 粗片目标大小 */
    private static final int COARSE_TARGET = 3000;
    /** 细片目标大小 */
    private static final int FINE_TARGET = 800;
    /** 细片最大大小 */
    private static final int FINE_MAX = 1500;

    /**
     * 分层切片结果
     */
    public record ChunkResult(
        List<CoarseChunk> coarseChunks,
        List<FineChunk> fineChunks,
        Map<String, Object> docMetadata
    ) {}

    public record CoarseChunk(
        int index,
        String content,
        String sectionTitle,
        Map<String, Object> metadata
    ) {}

    public record FineChunk(
        int index,
        String content,
        int parentCoarseIndex,
        Map<String, Object> metadata
    ) {}

    /**
     * 对文档文本执行分层切片
     * @param text 文档全文
     * @param docTitle 文档标题
     * @param docType 文档类型
     */
    public ChunkResult chunk(String text, String docTitle, String docType) {
        // 文档级元数据
        Map<String, Object> docMeta = new LinkedHashMap<>();
        docMeta.put("title", docTitle);
        docMeta.put("type", docType);
        docMeta.put("charCount", text.length());

        // Step 1: 粗粒度切片 — 按章节/大段落
        List<Section> sections = splitSections(text);
        log.info("分层切片: {}章节, textLen={}", sections.size(), text.length());

        // Step 2: 生成粗片
        List<CoarseChunk> coarseChunks = new ArrayList<>();
        List<FineChunk> fineChunks = new ArrayList<>();

        for (int i = 0; i < sections.size(); i++) {
            Section sec = sections.get(i);
            if (sec.content.isBlank()) continue;

            // 如果章节内容过长，拆分为多个粗片
            List<String> coarseParts = splitToTarget(sec.content, COARSE_TARGET, 5000);
            for (int cp = 0; cp < coarseParts.size(); cp++) {
                int coarseIdx = coarseChunks.size();
                Map<String, Object> cm = new LinkedHashMap<>();
                cm.put("section", sec.title);
                cm.put("sectionIndex", i + 1);
                cm.put("coarsePart", coarseParts.size() > 1 ? (cp + 1) : 0);
                coarseChunks.add(new CoarseChunk(coarseIdx, coarseParts.get(cp).trim(), sec.title, cm));

                // Step 3: 细粒度切片 — 在粗片内部
                List<String> fineParts = splitToTarget(coarseParts.get(cp), FINE_TARGET, FINE_MAX);
                for (int fp = 0; fp < fineParts.size(); fp++) {
                    Map<String, Object> fm = new LinkedHashMap<>();
                    fm.put("section", sec.title);
                    fm.put("sectionIndex", i + 1);
                    fm.put("finePart", fp + 1);
                    fm.put("fineTotal", fineParts.size());
                    fineChunks.add(new FineChunk(fineChunks.size(), fineParts.get(fp).trim(), coarseIdx, fm));
                }
            }
        }

        log.info("分层切片完成: {} coarse + {} fine", coarseChunks.size(), fineChunks.size());
        return new ChunkResult(coarseChunks, fineChunks, docMeta);
    }

    /**
     * 按章节标题分割文档
     */
    private List<Section> splitSections(String text) {
        List<Section> sections = new ArrayList<>();
        // 匹配常见的章节标题模式
        Pattern headingPattern = Pattern.compile(
            "(?:^|\\n)((?:第[一二三四五六七八九十\\d]+[章节部分篇]|(?:\\d+\\.)+\\s*|#{1,4}\\s+|【[^】]+】).*?)(?=\\n|$)",
            Pattern.MULTILINE
        );

        Matcher m = headingPattern.matcher(text);
        int lastEnd = 0;
        String currentTitle = "正文";

        while (m.find()) {
            // 保存上一个章节
            if (m.start() > lastEnd) {
                String body = text.substring(lastEnd, m.start());
                if (!body.isBlank()) {
                    sections.add(new Section(currentTitle, body));
                }
            }
            currentTitle = m.group(1).trim().replaceAll("[#\\s]+", " ").trim();
            if (currentTitle.length() > 60) currentTitle = currentTitle.substring(0, 60) + "...";
            lastEnd = m.end();
        }

        // 最后一个章节
        if (lastEnd < text.length()) {
            String body = text.substring(lastEnd);
            if (!body.isBlank()) {
                sections.add(new Section(currentTitle, body));
            }
        }

        // 如果没有找到章节，整篇作为一个章节
        if (sections.isEmpty() && !text.isBlank()) {
            sections.add(new Section("正文", text));
        }

        return sections;
    }

    /**
     * 将文本按目标大小分割
     */
    private List<String> splitToTarget(String text, int targetSize, int maxSize) {
        List<String> parts = new ArrayList<>();
        if (text.length() <= maxSize) {
            parts.add(text);
            return parts;
        }

        // 先按段落分割
        String[] paragraphs = text.split("\\n\\s*\\n");
        StringBuilder current = new StringBuilder();

        for (String para : paragraphs) {
            String trimmed = para.trim();
            if (trimmed.isEmpty()) continue;

            if (current.length() + trimmed.length() > maxSize && current.length() > targetSize / 2) {
                parts.add(current.toString().trim());
                current = new StringBuilder();
            }
            if (current.length() > 0) current.append("\n\n");
            current.append(trimmed);
        }
        if (current.length() > 0) parts.add(current.toString().trim());

        // 如果仍有超大片，按句子细分
        List<String> finalParts = new ArrayList<>();
        for (String part : parts) {
            if (part.length() <= maxSize) {
                finalParts.add(part);
            } else {
                String[] sentences = part.split("(?<=[。！？.!?])\\s*");
                StringBuilder sb = new StringBuilder();
                for (String s : sentences) {
                    if (sb.length() + s.length() > maxSize && sb.length() > 0) {
                        finalParts.add(sb.toString().trim());
                        sb = new StringBuilder();
                    }
                    sb.append(s);
                }
                if (sb.length() > 0) finalParts.add(sb.toString().trim());
            }
        }

        return finalParts.isEmpty() ? List.of(text) : finalParts;
    }

    private record Section(String title, String content) {}
}
