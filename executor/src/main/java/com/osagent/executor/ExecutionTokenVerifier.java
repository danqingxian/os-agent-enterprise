package com.osagent.executor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 审批票据校验（特权侧独立执行，不信任 Backend 的"我已经审过了"）。
 *
 * 票据格式：v2.&lt;runId&gt;.&lt;approvalId&gt;.&lt;expiresAt&gt;.&lt;nonce&gt;.&lt;base64url(tool)&gt;.&lt;argsHash&gt;.&lt;sig&gt;
 * （工具名本身含点号，故做 base64url 编码，避免与分隔符冲突）
 *
 * 相比只校验签名与 runId 的旧版，这里额外强制两条性质：
 *  · 动作绑定：票据签的是"这一个工具 + 这一组参数"。为「删除 /tmp/a.txt」签发的票据不能拿去删别的路径，
 *    也不能拿去重启服务——即使属于同一个 run。
 *  · 一次性：nonce 用过即废，同一张票据无法在有效期内重放执行第二次。
 *
 * 这样"审批通过"从进程间的口头约定变成跨信任边界的密码学约束：Backend 出现逻辑漏洞
 * （漏判审批状态、复用票据）也无法让 Executor 执行未被逐条批准的变更。
 */
@Component
public class ExecutionTokenVerifier {
    @Value("${executor.shared-secret}")
    private String secret;

    /** 已消费的 nonce -> 过期时间戳（秒）。票据寿命很短，进程内记账即可；重启后旧票据也已过期。 */
    private final ConcurrentHashMap<String, Long> usedNonces = new ConcurrentHashMap<>();

    public boolean isValid(String token, long expectedRunId, String toolName, Map<String, Object> args) {
        return check(token, expectedRunId, toolName, args) == null;
    }

    /** 返回 null 表示通过；否则返回拒绝原因（便于审计与排错，不泄露密钥）。 */
    public String check(String token, long expectedRunId, String toolName, Map<String, Object> args) {
        if (token == null || token.isBlank()) return "no execution token";
        String[] parts = token.split("\\.", -1);
        if (parts.length != 8 || !"v2".equals(parts[0])) return "unsupported token format";
        try {
            long runId = Long.parseLong(parts[1]);
            long approvalId = Long.parseLong(parts[2]);
            long expiresAt = Long.parseLong(parts[3]);
            String nonce = parts[4];
            String boundTool = new String(Base64.getUrlDecoder().decode(parts[5]), StandardCharsets.UTF_8);
            String boundArgsHash = parts[6];
            if (runId != expectedRunId) return "token bound to another run";
            if (approvalId <= 0) return "token has no approval";
            long now = Instant.now().getEpochSecond();
            if (expiresAt < now) return "token expired";
            if (!boundTool.equals(toolName)) return "token bound to tool " + boundTool;
            if (!boundArgsHash.equals(argsHash(args))) return "token bound to different arguments";

            String claims = String.join(".", parts[0], parts[1], parts[2], parts[3], parts[4], parts[5], parts[6]);
            byte[] expected = hmac(claims);
            byte[] supplied = Base64.getUrlDecoder().decode(parts[7]);
            if (!MessageDigest.isEqual(expected, supplied)) return "bad signature";

            evictExpiredNonces(now);
            // 一次性：先占位再放行，重复提交同一张票据的第二次调用会被拒。
            if (usedNonces.putIfAbsent(nonce, expiresAt) != null) return "token already used";
            return null;
        } catch (Exception e) {
            return "malformed token";
        }
    }

    private void evictExpiredNonces(long now) {
        if (usedNonces.size() < 4096) {
            usedNonces.entrySet().removeIf(e -> e.getValue() < now);
        } else {
            usedNonces.clear();
        }
    }

    private byte[] hmac(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("cannot verify approval token", e);
        }
    }

    /**
     * 参数指纹。必须与 Backend 的 ExecutionTokenService.argsHash 逐字一致，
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

    /** 工具名编码：工具名含点号，必须编码后再放进以点分隔的票据 */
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
