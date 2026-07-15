package com.osagent.backend.agent;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.scheduler.Schedulers;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.*;

/**
 * SiliconFlow 视觉模型 OCR 服务。
 * 将 PDF 页面渲染为图像，使用 Qwen2.5-VL 等多模态模型提取文字。
 */
@Service
public class VisionOcrService {
    private static final Logger log = LoggerFactory.getLogger(VisionOcrService.class);

    @Value("${app.vision.api-key}")
    private String apiKey;

    @Value("${app.vision.base-url}")
    private String baseUrl;

    @Value("${app.vision.model}")
    private String model;

    private WebClient client() {
        return WebClient.builder()
                .baseUrl(baseUrl)
                .defaultHeader("Authorization", "Bearer " + apiKey)
                .build();
    }

    /**
     * 对 PDF 的 data URL 进行 OCR，返回识别文本。
     * 只采样前几个关键页（最多 5 页），避免 token 浪费。
     */
    public String ocrPdf(String dataUrl, int maxPages) {
        try {
            byte[] raw = decodeDataUrl(dataUrl);
            if (raw == null || raw.length == 0) {
                log.warn("OCR: 解码 data URL 失败");
                return null;
            }

            try (PDDocument doc = Loader.loadPDF(raw)) {
                int totalPages = doc.getNumberOfPages();
                int samplePages = Math.min(totalPages, maxPages);
                log.info("OCR: PDF共{}页, 采样{}页", totalPages, samplePages);

                PDFRenderer renderer = new PDFRenderer(doc);
                StringBuilder allText = new StringBuilder();

                for (int i = 0; i < samplePages; i++) {
                    log.info("OCR: 处理第{}/{}页", i + 1, samplePages);
                    BufferedImage image = renderer.renderImageWithDPI(i, 150);
                    String base64Image = bufferedImageToBase64(image);
                    String pageText = callVisionApi(base64Image);
                    if (pageText != null && !pageText.isBlank()) {
                        allText.append("【第").append(i + 1).append("页】\n").append(pageText.trim()).append("\n\n");
                    }
                }

                String result = allText.toString().trim();
                log.info("OCR: 完成, 提取{}字符", result.length());
                return result.isEmpty() ? null : result;
            }
        } catch (Exception e) {
            log.error("OCR 失败: {}", e.getMessage(), e);
            return null;
        }
    }

    private String callVisionApi(String base64Image) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            body.put("temperature", 0.1);
            body.put("max_tokens", 2000);

            List<Map<String, Object>> content = new ArrayList<>();
            Map<String, Object> textPart = new LinkedHashMap<>();
            textPart.put("type", "text");
            textPart.put("text", "请识别并完整提取图片中的所有文字内容。只返回识别出的文字。");
            content.add(textPart);

            Map<String, Object> imagePart = new LinkedHashMap<>();
            imagePart.put("type", "image_url");
            imagePart.put("image_url", Map.of("url", "data:image/png;base64," + base64Image));
            content.add(imagePart);

            Map<String, Object> message = new LinkedHashMap<>();
            message.put("role", "user");
            message.put("content", content);

            body.put("messages", List.of(message));

            @SuppressWarnings("unchecked")
            Map<String, Object> resp = client().post()
                    .uri("/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .retrieve()
                    .bodyToMono(Map.class)
                    .timeout(Duration.ofSeconds(30))
                    .subscribeOn(Schedulers.boundedElastic())
                    .block();

            if (resp != null && resp.containsKey("choices")) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> choices = (List<Map<String, Object>>) resp.get("choices");
                if (!choices.isEmpty()) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> msg = (Map<String, Object>) choices.get(0).get("message");
                    return (String) msg.get("content");
                }
            }
            log.warn("OCR: 视觉模型返回空");
            return null;
        } catch (Exception e) {
            log.warn("OCR: 视觉API调用失败: {}", e.getMessage());
            return null;
        }
    }

    private byte[] decodeDataUrl(String dataUrl) {
        try {
            int commaIdx = dataUrl.indexOf(',');
            if (commaIdx < 0) return null;
            return Base64.getDecoder().decode(dataUrl.substring(commaIdx + 1));
        } catch (Exception e) {
            return null;
        }
    }

    private String bufferedImageToBase64(BufferedImage image) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bos);
        return Base64.getEncoder().encodeToString(bos.toByteArray());
    }
}
