package com.osagent.backend.service;

import io.minio.*;
import io.minio.errors.*;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.*;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.UUID;

@Service
public class MinioService {
    private static final Logger log = LoggerFactory.getLogger(MinioService.class);

    @Value("${app.minio.endpoint}")
    private String endpoint;

    @Value("${app.minio.access-key}")
    private String accessKey;

    @Value("${app.minio.secret-key}")
    private String secretKey;

    @Value("${app.minio.bucket}")
    private String bucket;

    private MinioClient client;

    @PostConstruct
    public void init() {
        try {
            client = MinioClient.builder()
                    .endpoint(endpoint)
                    .credentials(accessKey, secretKey)
                    .build();
            // 确保 bucket 存在
            boolean found = client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
            if (!found) {
                client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
                log.info("MinIO bucket created: {}", bucket);
            }
            log.info("MinioService initialized, endpoint={}, bucket={}", endpoint, bucket);
        } catch (Exception e) {
            log.error("MinIO 初始化失败: {}", e.getMessage(), e);
        }
    }

    /**
     * 上传文件到 MinIO，返回对象路径
     */
    public String upload(String fileName, InputStream data, long size, String contentType) throws Exception {
        String objectName = "knowledge/" + UUID.randomUUID() + "/" + fileName;
        client.putObject(PutObjectArgs.builder()
                .bucket(bucket)
                .object(objectName)
                .stream(data, size, -1)
                .contentType(contentType)
                .build());
        log.info("MinIO upload: {} -> {}", fileName, objectName);
        return objectName;
    }

    /**
     * 从 MinIO 下载文件内容，返回 data URL 格式（兼容 DocumentParserService）。
     * 格式: data:{mime};base64,{content}
     */
    public String downloadAsDataUrl(String objectName, String mimeType) throws Exception {
        try (InputStream is = client.getObject(GetObjectArgs.builder()
                .bucket(bucket)
                .object(objectName)
                .build())) {
            byte[] bytes = is.readAllBytes();
            String b64 = Base64.getEncoder().encodeToString(bytes);
            String dataUrl = "data:" + (mimeType != null ? mimeType : "application/octet-stream") + ";base64," + b64;
            log.info("MinIO download: {} ({} bytes)", objectName, bytes.length);
            return dataUrl;
        }
    }

    /**
     * 从 MinIO 下载文件内容，返回纯 Base64 字符串
     */
    public String downloadAsBase64(String objectName) throws Exception {
        try (InputStream is = client.getObject(GetObjectArgs.builder()
                .bucket(bucket)
                .object(objectName)
                .build())) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            byte[] bytes = bos.toByteArray();
            String b64 = Base64.getEncoder().encodeToString(bytes);
            log.info("MinIO download: {} ({} bytes, base64 {} chars)", objectName, bytes.length, b64.length());
            return b64;
        }
    }

    /**
     * 从 MinIO 下载文件内容为字符串（用于文本文件）
     */
    public String downloadAsString(String objectName) throws Exception {
        try (InputStream is = client.getObject(GetObjectArgs.builder()
                .bucket(bucket)
                .object(objectName)
                .build())) {
            return new String(is.readAllBytes(), "UTF-8");
        }
    }

    /**
     * 删除 MinIO 对象
     */
    public void delete(String objectName) {
        try {
            client.removeObject(RemoveObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectName)
                    .build());
        } catch (Exception e) {
            log.warn("MinIO delete failed: {} - {}", objectName, e.getMessage());
        }
    }
}
