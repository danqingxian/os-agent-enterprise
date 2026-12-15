package com.osagent.backend.service;

import com.osagent.backend.controller.ToolPolicyController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 审批票据签发与模板校验的回归测试。
 *
 * 参数指纹用**字面值**锁定：Executor 侧的同名测试断言同一个值，
 * 因此任何一侧改了归一化规则都会立刻红灯，而不是等到线上"已审批的变更被判参数不符"。
 */
class ExecutionTokenServiceTest {
    /** canonical({"path":"/tmp/a.txt"}) = "{path=/tmp/a.txt;}" 的 SHA-256 前 32 位 */
    private static final String HASH_PATH_TMP_A = "e5c09dbc802732ed2a4ba5c25926ab9d";
    /** canonical({"limit":5,"path":"/tmp/x"}) = "{limit=5;path=/tmp/x;}" 的 SHA-256 前 32 位 */
    private static final String HASH_LIMIT_PATH = "4e13d56cde29343691a7bb5a19613ac8";

    private ExecutionTokenService tokens;

    @BeforeEach
    void setUp() {
        tokens = new ExecutionTokenService();
        ReflectionTestUtils.setField(tokens, "secret", "test-secret-must-be-long-and-random-123456789");
        ReflectionTestUtils.setField(tokens, "ttlSeconds", 900L);
        ReflectionTestUtils.setField(tokens, "callTtlSeconds", 120L);
    }

    @Test
    void argumentFingerprintMatchesExecutorContract() {
        assertEquals(HASH_PATH_TMP_A, ExecutionTokenService.argsHash(Map.of("path", "/tmp/a.txt")));

        Map<String, Object> ordered = new LinkedHashMap<>();
        ordered.put("limit", 5);
        ordered.put("path", "/tmp/x");
        Map<String, Object> reversedWithDouble = new LinkedHashMap<>();
        reversedWithDouble.put("path", "/tmp/x");
        reversedWithDouble.put("limit", 5.0);
        assertEquals(HASH_LIMIT_PATH, ExecutionTokenService.argsHash(ordered));
        assertEquals(HASH_LIMIT_PATH, ExecutionTokenService.argsHash(reversedWithDouble),
            "键序与 5/5.0 的差异不能改变指纹，否则同一次审批会被判参数不符");
    }

    @Test
    void callTokenIsDerivedAndBoundToToolAndArguments() {
        String grant = tokens.issue(42L, 7L);
        String call = tokens.deriveCall(grant, 42L, "os.file.delete", Map.of("path", "/tmp/a.txt"));

        assertNotNull(call);
        String[] parts = call.split("\\.", -1);
        assertEquals(8, parts.length);
        assertEquals("v2", parts[0]);
        assertEquals("42", parts[1]);
        assertEquals("7", parts[2]);
        assertEquals(ExecutionTokenService.encodeTool("os.file.delete"), parts[5]);
        assertEquals(HASH_PATH_TMP_A, parts[6]);
    }

    @Test
    void callTokenIsRefusedForForeignRunTamperedOrMissingGrant() {
        String grant = tokens.issue(42L, 7L);
        assertNull(tokens.deriveCall(grant, 43L, "os.file.delete", Map.of()), "跨 run 不得派生");
        assertNull(tokens.deriveCall(grant.substring(0, grant.length() - 2) + "xx", 42L, "os.file.delete", Map.of()),
            "签名被篡改的凭证不得派生");
        assertNull(tokens.deriveCall(null, 42L, "os.file.delete", Map.of()));
        assertNull(tokens.deriveCall("", 42L, "os.file.delete", Map.of()));
    }

    @Test
    void eachDerivationProducesAFreshOneTimeNonce() {
        String grant = tokens.issue(42L, 7L);
        String a = tokens.deriveCall(grant, 42L, "os.file.delete", Map.of("path", "/tmp/a.txt"));
        String b = tokens.deriveCall(grant, 42L, "os.file.delete", Map.of("path", "/tmp/a.txt"));
        assertNotEquals(a.split("\\.")[4], b.split("\\.")[4], "每次调用都必须是新的一次性 nonce");
    }

    /** 注册工具的模板是唯一的自由输入，必须挡住"注册即绕过工具白名单"。 */
    @Test
    void templateRegistrationRefusesShellInterpretersAndForeignBinaries() {
        assertDoesNotThrow(() -> ToolPolicyController.validateTemplate("systemctl status nginx.service"));
        assertDoesNotThrow(() -> ToolPolicyController.validateTemplate("/usr/bin/cat /etc/nginx/nginx.conf"));
        assertDoesNotThrow(() -> ToolPolicyController.validateTemplate("{\"composite\":[]}"));

        assertThrows(ResponseStatusException.class, () -> ToolPolicyController.validateTemplate("bash -c {cmd}"));
        assertThrows(ResponseStatusException.class, () -> ToolPolicyController.validateTemplate("sudo systemctl restart nginx.service"));
        assertThrows(ResponseStatusException.class, () -> ToolPolicyController.validateTemplate("cat /etc/passwd; rm -rf /tmp/x"));
        assertThrows(ResponseStatusException.class, () -> ToolPolicyController.validateTemplate("/home/appuser/evil.sh"));
    }
}
