package com.osagent.backend.agent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.*;

/**
 * PaddleOCR 云端 OCR 服务（PaddleOCR-VL-1.6）。
 * 
 * 流程：提交 Job → 轮询状态 → 下载 Markdown 结果
 * 支持 PDF 扫描件、图片中表格、公式、排版的精准识别。
 */
@Service
public class PaddleOcrService {
    private static final Logger log = LoggerFactory.getLogger(PaddleOcrService.class);

    @Value("${app.paddleocr.api-url}")
    private String apiUrl;

    @Value("${app.paddleocr.token}")
    private String token;

    @Value("${app.paddleocr.model}")
    private String model;

    @Value("${app.paddleocr.poll-interval-ms}")
    private long pollIntervalMs;

    @Value("${app.paddleocr.max-wait-seconds}")
    private int maxWaitSeconds;

    private WebClient client() {
        return WebClient.builder()
                .defaultHeader("Authorization", "Bearer " + token)
                .build();
    }

    /**
     * 对本地文件的二进制内容进行 OCR
     * @param fileBytes 文件二进制数据
     * @param fileName 文件名（用于日志）
     * @return 识别后的 Markdown 文本；失败返回 null
     */
    public String ocr(byte[] fileBytes, String fileName) {
        try {
            // Step 1: 提交 OCR Job
            log.info("PaddleOCR: 提交作业, file={}, size={}KB", fileName, fileBytes.length / 1024);
            String jobId = submitJob(fileBytes, fileName);
            if (jobId == null) {
                log.error("PaddleOCR: 提交作业失败");
                return null;
            }
            log.info("PaddleOCR: 作业已提交, jobId={}", jobId);

            // Step 2: 轮询等待完成
            String markdownUrl = pollJob(jobId);
            if (markdownUrl == null) {
                log.error("PaddleOCR: 作业未完成或失败");
                return null;
            }

            // Step 3: 下载 Markdown 结果
            String markdown = downloadMarkdown(markdownUrl);
            log.info("PaddleOCR: 完成, markdownLen={}", markdown != null ? markdown.length() : 0);
            return markdown;

        } catch (Exception e) {
            log.error("PaddleOCR 异常: {}", e.getMessage(), e);
            return null;
        }
    }

    /**
     * 对 URL 文件进行 OCR（从 MinIO 等远程路径）
     */
    public String ocrUrl(String fileUrl) {
        try {
            log.info("PaddleOCR: 提交URL作业, url={}", fileUrl);

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("fileUrl", fileUrl);
            payload.put("model", model);
            payload.put("optionalPayload", Map.of(
                "useDocOrientationClassify", false,
                "useDocUnwarping", false,
                "useChartRecognition", false
            ));

            @SuppressWarnings("unchecked")
            Map<String, Object> resp = client().post()
                    .uri(apiUrl)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(payload)
                    .retrieve()
                    .bodyToMono(Map.class)
                    .timeout(Duration.ofSeconds(30))
                    .subscribeOn(Schedulers.boundedElastic())
                    .block();

            if (resp == null || !resp.containsKey("data")) return null;
            @SuppressWarnings("unchecked")
            Map<String, Object> data = (Map<String, Object>) resp.get("data");
            String jobId = (String) data.get("jobId");
            log.info("PaddleOCR URL: 作业已提交, jobId={}", jobId);

            String markdownUrl = pollJob(jobId);
            if (markdownUrl == null) return null;
            return downloadMarkdown(markdownUrl);

        } catch (Exception e) {
            log.error("PaddleOCR URL异常: {}", e.getMessage(), e);
            return null;
        }
    }

    // ── 内部方法 ──

    private String submitJob(byte[] fileBytes, String fileName) {
        try {
            org.springframework.core.io.ByteArrayResource resource =
                new org.springframework.core.io.ByteArrayResource(fileBytes) {
                    @Override
                    public String getFilename() { return fileName; }
                };

            @SuppressWarnings("unchecked")
            Map<String, Object> resp = client().post()
                    .uri(apiUrl)
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(org.springframework.web.reactive.function.BodyInserters
                        .fromMultipartData("model", model)
                        .with("optionalPayload", "{\"useDocOrientationClassify\":false,\"useDocUnwarping\":false,\"useChartRecognition\":false}")
                        .with("file", resource))
                    .retrieve()
                    .bodyToMono(Map.class)
                    .timeout(Duration.ofSeconds(30))
                    .subscribeOn(Schedulers.boundedElastic())
                    .block();

            if (resp == null || !resp.containsKey("data")) {
                log.warn("PaddleOCR 提交响应异常: {}", resp);
                return null;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> data = (Map<String, Object>) resp.get("data");
            return (String) data.get("jobId");

        } catch (Exception e) {
            log.error("PaddleOCR 提交失败: {}", e.getMessage(), e);
            return null;
        }
    }

    private String pollJob(String jobId) {
        long start = System.currentTimeMillis();
        long maxWaitMs = maxWaitSeconds * 1000L;

        while (System.currentTimeMillis() - start < maxWaitMs) {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> resp = client().get()
                        .uri(apiUrl + "/" + jobId)
                        .retrieve()
                        .bodyToMono(Map.class)
                        .timeout(Duration.ofSeconds(10))
                        .subscribeOn(Schedulers.boundedElastic())
                        .block();

                if (resp == null || !resp.containsKey("data")) {
                    log.warn("PaddleOCR 轮询响应异常");
                    return null;
                }

                @SuppressWarnings("unchecked")
                Map<String, Object> data = (Map<String, Object>) resp.get("data");
                String state = (String) data.get("state");

                switch (state) {
                    case "done" -> {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> extractProgress = (Map<String, Object>) data.get("extractProgress");
                        Object pages = extractProgress != null ? extractProgress.get("extractedPages") : "?";
                        log.info("PaddleOCR: 完成, pages={}", pages);
                        @SuppressWarnings("unchecked")
                        Map<String, Object> resultUrl = (Map<String, Object>) data.get("resultUrl");
                        return (String) resultUrl.get("jsonUrl");
                    }
                    case "failed" -> {
                        String errorMsg = (String) data.get("errorMsg");
                        log.error("PaddleOCR: 作业失败, error={}", errorMsg);
                        return null;
                    }
                    case "running" -> {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> ep = (Map<String, Object>) data.get("extractProgress");
                        if (ep != null) {
                            log.info("PaddleOCR: 运行中, {}/{} 页", ep.get("extractedPages"), ep.get("totalPages"));
                        } else {
                            log.info("PaddleOCR: 运行中...");
                        }
                    }
                    default -> log.info("PaddleOCR: 状态={}", state);
                }

                Thread.sleep(pollIntervalMs);

            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            } catch (Exception e) {
                log.warn("PaddleOCR 轮询异常: {}", e.getMessage());
                try { Thread.sleep(pollIntervalMs); } catch (InterruptedException ie) { return null; }
            }
        }

        log.warn("PaddleOCR: 超时({}s)", maxWaitSeconds);
        return null;
    }

    private String downloadMarkdown(String jsonlUrl) {
        try {
            String response = client().get()
                    .uri(jsonlUrl)
                    .retrieve()
                    .bodyToMono(String.class)
                    .timeout(Duration.ofSeconds(60))
                    .subscribeOn(Schedulers.boundedElastic())
                    .block();

            if (response == null) return null;

            // 解析 JSONL 结果
            StringBuilder md = new StringBuilder();
            String[] lines = response.split("\n");
            int pageNo = 1;
            for (String line : lines) {
                line = line.trim();
                if (line.isEmpty()) continue;
                try {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> parsed = new com.fasterxml.jackson.databind.ObjectMapper()
                        .readValue(line, Map.class);
                    @SuppressWarnings("unchecked")
                    Map<String, Object> result = (Map<String, Object>) parsed.get("result");
                    if (result != null) {
                        @SuppressWarnings("unchecked")
                        List<Map<String, Object>> layoutResults = (List<Map<String, Object>>) result.get("layoutParsingResults");
                        if (layoutResults != null) {
                            for (Map<String, Object> layout : layoutResults) {
                                @SuppressWarnings("unchecked")
                                Map<String, Object> markdown = (Map<String, Object>) layout.get("markdown");
                                if (markdown != null && markdown.get("text") != null) {
                                    md.append("【第").append(pageNo).append("页】\n");
                                    md.append(markdown.get("text")).append("\n\n");
                                }
                            }
                        }
                    }
                } catch (Exception e) {
                    log.warn("PaddleOCR 解析行失败: {}", e.getMessage());
                }
                pageNo++;
            }

            return md.toString().trim().isEmpty() ? null : md.toString().trim();

        } catch (Exception e) {
            log.error("PaddleOCR 下载Markdown失败: {}", e.getMessage(), e);
            return null;
        }
    }
}
