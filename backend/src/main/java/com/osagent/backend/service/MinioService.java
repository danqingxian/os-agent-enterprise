package com.osagent.backend.service;

import io.minio.*;
import io.minio.errors.*;
import jakarta.annotation.PostConstruct;
import okhttp3.OkHttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.net.ssl.*;
import java.io.*;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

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

    /** 仅供隔离开发环境调试自签名证书。 */
    @Value("${app.minio.trust-all:false}")
    private boolean trustAll;

    private MinioClient client;

    @PostConstruct
    public void init() {
        if (endpoint.isBlank() || accessKey.isBlank() || secretKey.isBlank()) {
            log.info("未配置 MinIO，跳过对象存储初始化");
            return;
        }
        try {
            MinioClient.Builder builder = MinioClient.builder()
                    .endpoint(endpoint)
                    .credentials(accessKey, secretKey);
            if (trustAll) builder.httpClient(buildTrustAllClient());
            client = builder.build();
            // 确保 bucket 存在
            boolean found = client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
            if (!found) {
                client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
                log.info("MinIO bucket created: {}", bucket);
            }
            log.info("MinioService initialized, endpoint={}, bucket={}, trustAll={}", endpoint, bucket, trustAll);
        } catch (Exception e) {
            log.error("MinIO 初始化失败: {}", e.getMessage(), e);
        }
    }

    /** 构建信任所有证书的 OkHttp Client（仅 trust-all=true 时使用，用于 SM2 等非标准证书的开发环境） */
    private OkHttpClient buildTrustAllClient() throws Exception {
        TrustManager[] trustAll = new TrustManager[]{ new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }};
        SSLContext sc = SSLContext.getInstance("TLS");
        sc.init(null, trustAll, new SecureRandom());
        return new OkHttpClient.Builder()
                .sslSocketFactory(sc.getSocketFactory(), (X509TrustManager) trustAll[0])
                .hostnameVerifier((host, session) -> true)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build();
    }

    /** 统一获取 MinIO 客户端，未初始化时抛出明确错误（避免 NullPointerException 变成 500 堆栈） */
    private MinioClient clientOrThrow() {
        if (client == null) throw new IllegalStateException("MinIO 未初始化，请检查对象存储配置及服务状态");
        return client;
    }

    /**
     * 上传文件到 MinIO，返回对象路径
     */
    public String upload(String fileName, InputStream data, long size, String contentType) throws Exception {
        String objectName = "knowledge/" + UUID.randomUUID() + "/" + fileName;
        clientOrThrow().putObject(PutObjectArgs.builder()
                .bucket(bucket)
                .object(objectName)
                .stream(data, size, -1)
                .contentType(contentType)
                .build());
        log.info("MinIO upload: {} -> {}", fileName, objectName);
        return objectName;
    }

    /**
     * 上传用户头像到 MinIO（独立目录），返回对象路径
     */
    public String uploadAvatar(String fileName, InputStream data, long size, String contentType) throws Exception {
        String objectName = "avatar/" + UUID.randomUUID() + "/" + fileName;
        clientOrThrow().putObject(PutObjectArgs.builder()
                .bucket(bucket)
                .object(objectName)
                .stream(data, size, -1)
                .contentType(contentType)
                .build());
        log.info("MinIO avatar upload: {} -> {}", fileName, objectName);
        return objectName;
    }

    /**
     * 从 MinIO 下载文件原始字节
     */
    public byte[] downloadBytes(String objectName) throws Exception {
        try (InputStream is = clientOrThrow().getObject(GetObjectArgs.builder()
                .bucket(bucket)
                .object(objectName)
                .build())) {
            byte[] bytes = is.readAllBytes();
            log.info("MinIO download: {} ({} bytes)", objectName, bytes.length);
            return bytes;
        }
    }

    /**
     * 从 MinIO 下载文件内容，返回 data URL 格式（兼容 DocumentParserService）。
     * 格式: data:{mime};base64,{content}
     */
    public String downloadAsDataUrl(String objectName, String mimeType) throws Exception {
        try (InputStream is = clientOrThrow().getObject(GetObjectArgs.builder()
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
        try (InputStream is = clientOrThrow().getObject(GetObjectArgs.builder()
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
        try (InputStream is = clientOrThrow().getObject(GetObjectArgs.builder()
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
            clientOrThrow().removeObject(RemoveObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectName)
                    .build());
        } catch (Exception e) {
            log.warn("MinIO delete failed: {} - {}", objectName, e.getMessage());
        }
    }
}
