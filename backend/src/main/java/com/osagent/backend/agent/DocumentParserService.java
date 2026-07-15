package com.osagent.backend.agent;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.Base64;

/**
 * 文档解析服务：PDF（PDFBox）+ Office（Apache POI 带表格/层级）
 */
@Service
public class DocumentParserService {
    private static final Logger log = LoggerFactory.getLogger(DocumentParserService.class);

    public String extractText(String dataUrl, String docType) {
        if (dataUrl == null || dataUrl.isEmpty()) return null;
        byte[] raw = decodeDataUrl(dataUrl);
        if (raw == null || raw.length == 0) return null;
        try {
            return switch (docType) {
                case "PDF"  -> extractPdfText(raw);
                case "Word" -> extractDocxText(raw);
                case "Excel", "PPT" -> extractXlsxText(raw);
                default     -> extractByMime(dataUrl, raw);
            };
        } catch (Exception e) {
            log.warn("解析 {} 文件失败: {}", docType, e.getMessage());
            return null;
        }
    }

    private byte[] decodeDataUrl(String dataUrl) {
        try {
            int commaIdx = dataUrl.indexOf(',');
            if (commaIdx < 0) return null;
            return Base64.getDecoder().decode(dataUrl.substring(commaIdx + 1));
        } catch (Exception e) {
            log.warn("Base64 解码失败: {}", e.getMessage());
            return null;
        }
    }

    private String extractByMime(String dataUrl, byte[] raw) {
        String mime = extractMime(dataUrl);
        if (mime == null) return null;
        try {
            if (mime.contains("pdf")) return extractPdfText(raw);
            if (mime.contains("word") || mime.contains("document")) return extractDocxText(raw);
            if (mime.contains("excel") || mime.contains("spreadsheet")
                || mime.contains("powerpoint") || mime.contains("presentation"))
                return extractXlsxText(raw);
        } catch (Exception e) {
            log.warn("MIME 兜底解析失败: {}", e.getMessage());
        }
        return null;
    }

    private String extractMime(String dataUrl) {
        int start = dataUrl.indexOf(':') + 1;
        int end = dataUrl.indexOf(';');
        if (start > 0 && end > start) return dataUrl.substring(start, end);
        return null;
    }

    private String extractPdfText(byte[] raw) throws Exception {
        try (PDDocument doc = Loader.loadPDF(raw)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            String text = stripper.getText(doc);
            return (text != null && !text.isBlank()) ? text.trim() : null;
        }
    }

    private String extractDocxText(byte[] raw) throws Exception {
        try (InputStream is = new ByteArrayInputStream(raw);
             XWPFDocument doc = new XWPFDocument(is);
             XWPFWordExtractor extractor = new XWPFWordExtractor(doc)) {
            String text = extractor.getText();
            return (text != null && !text.isBlank()) ? text.trim() : null;
        }
    }

    private String extractXlsxText(byte[] raw) throws Exception {
        try (InputStream is = new ByteArrayInputStream(raw);
             XSSFWorkbook workbook = new XSSFWorkbook(is)) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
                XSSFSheet sheet = workbook.getSheetAt(i);
                if (sheet == null) continue;
                sb.append("【").append(sheet.getSheetName()).append("】\n");
                for (int r = 0; r <= sheet.getLastRowNum(); r++) {
                    XSSFRow row = sheet.getRow(r);
                    if (row == null) { sb.append('\n'); continue; }
                    for (int c = 0; c < row.getLastCellNum(); c++) {
                        XSSFCell cell = row.getCell(c);
                        if (cell != null) sb.append(getCellText(cell));
                        if (c < row.getLastCellNum() - 1) sb.append('\t');
                    }
                    sb.append('\n');
                }
                sb.append('\n');
            }
            return !sb.toString().trim().isEmpty() ? sb.toString().trim() : null;
        }
    }

    private String getCellText(XSSFCell cell) {
        return switch (cell.getCellType()) {
            case STRING  -> cell.getStringCellValue();
            case NUMERIC -> {
                double v = cell.getNumericCellValue();
                yield v == Math.floor(v) && !Double.isInfinite(v) ? String.valueOf((long) v) : String.valueOf(v);
            }
            case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
            case FORMULA -> {
                try { yield cell.getStringCellValue(); }
                catch (Exception e) { yield String.valueOf(cell.getNumericCellValue()); }
            }
            default -> "";
        };
    }
}
