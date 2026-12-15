package com.osagent.backend.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 审批凭据签发。分两级，避免"一次审批换来无限次任意变更"：
 *
 *  · 审批凭证 grant（v1.runId.approvalId.exp.nonce.sig）
 *      审批通过时签发一张，代表"这个 run 的这次审批成立"。它不能直接执行任何东西。
 *  · 调用票据 call token（v2.runId.approvalId.exp.nonce.base64url(tool).argsHash.sig）
 *      每次真正调用工具前，由 grant 派生一张，绑定「这一个工具 + 这一组参数」，一次性。
 *
 * Executor 只认 v2，并独立校验签名、时效、工具、参数指纹与 nonce 是否用过。
 * 因此 Backend 侧的逻辑漏洞（漏判审批、复用凭证）无法转化成未经逐条批准的变更。
 */
@Service
public class ExecutionTokenService {
    private final SecureRandom random = new SecureRandom();

    @Value("${app.executor.shared-secret}")
    private String secret;

    @Value("${app.executor.approval-token-ttl-seconds:900}")
    private long ttlSeconds;

    /** 单张调用票据的存活时间：只需覆盖一次工具调用，越短越好。 */
    @Value("${app.executor.call-token-ttl-seconds:120}")
    private long callTtlSeconds;

    /** 审批通过时签发的审批凭证（本身不可执行，只用于派生调用票据）。 */
    public String issue(long runId, long approvalId) {
        long expiresAt = Instant.now().getEpochSecond() + Math.max(60, ttlSeconds);
        String claims = "v1." + runId + "." + approvalId + "." + expiresAt + "." + nonce();
        return claims + "." + sign(claims);
    }

    /**
     * 由审批凭证派生"只能执行这一次、这一个动作"的调用票据。
     *
     * @return 绑定 tool+args 的一次性票据；grant 无效/过期/不属于该 run 时返回 null（调用方随即失去写权限）
     */
    public String deriveCall(String grant, long runId, String toolName, Map<String, Object> args) {
        if (grant == null || grant.isBlank() || toolName == null || toolName.isBlank()) return null;
        String[] parts = grant.split("\\.", -1);
        long approvalId;
        long grantExpiresAt;
        if (parts.length == 6 && "v1".equals(parts[0])) {
            try {
                if (Long.parseLong(parts[1]) != runId) return null;
                approvalId = Long.parseLong(parts[2]);
                grantExpiresAt = Long.parseLong(parts[3]);
            } catch (NumberFormatException e) {
                return null;
            }
            String claims = String.join(".", parts[0], parts[1], parts[2], parts[3], parts[4]);
            if (!MessageDigest.isEqual(sign(claims).getBytes(StandardCharsets.UTF_8),
                    parts[5].getBytes(StandardCharsets.UTF_8))) return null;
        } else if (parts.length == 8 && "v2".equals(parts[0])) {
            // 已经是调用票据（例如同一步骤重试）：按原审批重新派生一张新的一次性票据
            try {
                if (Long.parseLong(parts[1]) != runId) return null;
                approvalId = Long.parseLong(parts[2]);
                grantExpiresAt = Long.parseLong(parts[3]);
            } catch (NumberFormatException e) {
                return null;
            }
        } else {
            return null;
        }
        long now = Instant.now().getEpochSecond();
        if (approvalId <= 0 || grantExpiresAt < now) return null;
        long expiresAt = Math.min(grantExpiresAt, now + Math.max(30, callTtlSeconds));
        String claims = "v2." + runId + "." + approvalId + "." + expiresAt + "." + nonce()
                + "." + encodeTool(toolName) + "." + argsHash(args);
        return claims + "." + sign(claims);
    }

    private String nonce() {
        byte[] nonceBytes = new byte[18];
        random.nextBytes(nonceBytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(nonceBytes);
    }

    private String sign(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("cannot sign approval token", e);
        }
    }

    /**
     * 参数指纹。必须与 Executor 的 ExecutionTokenVerifier.argsHash 逐字一致，
     * 否则已审批的变更会被判为"参数不符"而拒绝执行。改动一侧必须同步另一侧。
     */
    public static String argsHash(Map<String, Object> args) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(canonical(args == null ? Map.of() : args).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.substring(0, 32);
        } catch (Exception e) {
            throw new IllegalStateException("cannot hash arguments", e);
        }
    }

    /** 工具名编码：工具名含点号，必须编码后再放进以点分隔的票据（与 Executor 侧一致） */
    public static String encodeTool(String tool) {
        return Base64.getUrlEncoder().withoutPadding()
            .encodeToString(String.valueOf(tool).getBytes(StandardCharsets.UTF_8));
    }

    /** 稳定序列化：Map 按键排序、数值归一（1 与 1.0 等价），保证两侧同构数据得到同一指纹。 */
    static String canonical(Object v) {
        if (v == null) return "~";
        if (v instanceof Map<?, ?> m) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) sorted.put(String.valueOf(e.getKey()), e.getValue());
            StringBuilder sb = new StringBuilder("{");
            for (Map.Entry<String, Object> e : sorted.entrySet())
                sb.append(e.getKey()).append('=').append(canonical(e.getValue())).append(';');
            return sb.append('}').toString();
        }
        if (v instanceof List<?> l) {
            StringBuilder sb = new StringBuilder("[");
            for (Object o : l) sb.append(canonical(o)).append(';');
            return sb.append(']').toString();
        }
        if (v instanceof Number n) {
            double d = n.doubleValue();
            if (!Double.isNaN(d) && !Double.isInfinite(d) && d == Math.rint(d) && Math.abs(d) < 9.0e18)
                return String.valueOf((long) d);
            return String.valueOf(d);
        }
        if (v instanceof Boolean b) return b ? "true" : "false";
        return String.valueOf(v);
    }
}
