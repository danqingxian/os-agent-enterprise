package com.osagent.executor;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ExecutionSecurityTest {
    private static final String SECRET = "test-secret-must-be-long-and-random-123456789";
    private static final String UNITS = "nginx.service os-agent-backend.service os-agent-executor.service";
    private ExecutionTokenVerifier tokenVerifier;
    private SignatureVerifier signatureVerifier;

    @BeforeEach
    void setUp() {
        tokenVerifier = new ExecutionTokenVerifier();
        ReflectionTestUtils.setField(tokenVerifier, "secret", SECRET);
        signatureVerifier = new SignatureVerifier();
        ReflectionTestUtils.setField(signatureVerifier, "secret", SECRET);
    }

    private SafeCommandExecutor executor() {
        SafeCommandExecutor executor = new SafeCommandExecutor(tokenVerifier);
        ReflectionTestUtils.setField(executor, "allowedUnitsRaw", UNITS);
        ReflectionTestUtils.setField(executor, "actiondUrl", "");
        ReflectionTestUtils.setField(executor, "workdir", System.getProperty("java.io.tmpdir"));
        return executor;
    }

    @Test
    void environmentLookupOnlyReturnsApprovedNames() {
        SafeCommandExecutor executor = executor();
        for (String name : List.of("EXECUTOR_SHARED_SECRET", "DB_PASSWORD", "CUSTOM_CREDENTIAL")) {
            ToolCallResponse result = executor.execute(new ToolCallRequest(
                42L, 1L, "os.env.get", Map.of("name", name), null, null));
            assertEquals("BLOCKED", result.status());
            assertTrue(result.stdout().isEmpty());
        }
        assertEquals("SUCCESS", executor.execute(new ToolCallRequest(
            42L, 1L, "os.env.get", Map.of("name", "LANG"), null, null)).status());
    }

    @Test
    void approvalTokenIsBoundToRunAndExpiry() {
        Map<String, Object> args = Map.of("path", "/tmp/a.txt");
        String valid = token(42, 7, Instant.now().getEpochSecond() + 60, "n1", "os.file.delete", args);
        assertTrue(tokenVerifier.isValid(valid, 42, "os.file.delete", args));

        String other = token(42, 7, Instant.now().getEpochSecond() + 60, "n2", "os.file.delete", args);
        assertFalse(tokenVerifier.isValid(other, 43, "os.file.delete", args), "token must not be reusable by another run");

        String expired = token(42, 7, Instant.now().getEpochSecond() - 1, "n3", "os.file.delete", args);
        assertFalse(tokenVerifier.isValid(expired, 42, "os.file.delete", args));
    }

    @Test
    void arbitraryOrTamperedTokenCannotEnableWrites() {
        Map<String, Object> args = Map.of("path", "/tmp/a.txt");
        assertFalse(tokenVerifier.isValid("anything", 42, "os.file.delete", args));
        String valid = token(42, 7, Instant.now().getEpochSecond() + 60, "n4", "os.file.delete", args);
        assertFalse(tokenVerifier.isValid(valid.substring(0, valid.length() - 2) + "xx", 42, "os.file.delete", args));
    }

    /** 审批的语义是"批准这一个动作"，不是"批准这个任务里的所有变更"。 */
    @Test
    void tokenIsBoundToExactToolAndArguments() {
        Map<String, Object> approved = Map.of("path", "/tmp/approved.txt");
        String t = token(42, 7, Instant.now().getEpochSecond() + 60, "n5", "os.file.delete", approved);

        assertEquals("token bound to different arguments",
            tokenVerifier.check(t, 42, "os.file.delete", Map.of("path", "/etc/passwd")));
        assertEquals("token bound to tool os.file.delete",
            tokenVerifier.check(t, 42, "os.service.restart", approved));
        assertNull(tokenVerifier.check(t, 42, "os.file.delete", approved));
    }

    /** 一次审批只能换来一次执行：同一张票据的第二次调用必须被拒。 */
    @Test
    void tokenCannotBeReplayed() {
        Map<String, Object> args = Map.of("path", "/tmp/a.txt");
        String t = token(42, 7, Instant.now().getEpochSecond() + 60, "replay-once", "os.file.delete", args);
        assertNull(tokenVerifier.check(t, 42, "os.file.delete", args));
        assertEquals("token already used", tokenVerifier.check(t, 42, "os.file.delete", args));
    }

    /** 参数指纹算法必须与 Backend 侧一致：这里锁定归一化规则（键序无关、1 与 1.0 等价）。 */
    @Test
    void argumentFingerprintIsOrderInsensitiveAndNumberNormalised() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("limit", 5);
        a.put("path", "/tmp/x");
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("path", "/tmp/x");
        b.put("limit", 5.0);
        assertEquals(ExecutionTokenVerifier.argsHash(a), ExecutionTokenVerifier.argsHash(b));
        assertNotEquals(ExecutionTokenVerifier.argsHash(a), ExecutionTokenVerifier.argsHash(Map.of("path", "/tmp/y", "limit", 5)));
    }

    @Test
    void requestSignatureIsMandatoryAndTamperEvident() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("runId", 42L);
        body.put("nodeId", 1L);
        body.put("toolName", "os.disk.usage");
        body.put("args", Map.of());
        body.put("executionToken", null);
        body.put("template", null);
        String payload = new ObjectMapper().writeValueAsString(body);
        String signature = Base64.getEncoder().encodeToString(hmac(payload));

        assertDoesNotThrow(() -> signatureVerifier.verifyPayload(signature, payload));
        assertThrows(ResponseStatusException.class,
            () -> signatureVerifier.verifyPayload(null, payload));
        assertThrows(ResponseStatusException.class,
            () -> signatureVerifier.verifyPayload(signature, payload + "tampered"));
    }

    /**
     * systemctl 认为 nginx 与 nginx.service 等价，但 sudoers/polkit 是逐字匹配。
     * 对外发出的单元名必须是带后缀的全名，否则白名单永远命中不了（历史故障）。
     */
    @Test
    void serviceUnitIsNormalisedToFullUnitNameAndCheckedAgainstAllowlist() {
        ToolCallResponse dry = executor().execute(new ToolCallRequest(
            42L, 1L, "os.service.restart", Map.of("serviceName", "nginx", "dryRun", true), null, null));
        assertEquals("DRY_RUN", dry.status());
        assertTrue(dry.stdout().contains("nginx.service"), "unit name must carry .service suffix: " + dry.stdout());

        ToolCallResponse denied = executor().execute(new ToolCallRequest(
            42L, 1L, "os.service.restart", Map.of("serviceName", "sshd", "dryRun", true), null, null));
        assertEquals("FAILED", denied.status());
        assertTrue(denied.stderr().contains("service not allowed"), denied.stderr());
    }

    /** 注册模板不能变成"绕过工具白名单"的通道。 */
    @Test
    void templateRefusesInterpretersAndNonSystemBinaries() {
        assertDoesNotThrow(() -> SafeCommandExecutor.assertTemplateExecutableAllowed("/usr/bin/systemctl"));
        assertThrows(SecurityException.class, () -> SafeCommandExecutor.assertTemplateExecutableAllowed("/usr/bin/bash"));
        assertThrows(SecurityException.class, () -> SafeCommandExecutor.assertTemplateExecutableAllowed("/usr/bin/python3"));
        assertThrows(SecurityException.class, () -> SafeCommandExecutor.assertTemplateExecutableAllowed("/usr/bin/sudo"));
        assertThrows(SecurityException.class, () -> SafeCommandExecutor.assertTemplateExecutableAllowed("/home/appuser/evil.sh"));
    }

    /** 归档日志才可清理；活跃日志与数据库日志在 OS 侧 helper 之前先被这里挡住。 */
    @Test
    void archivedLogDetectionExcludesActiveAndDatabaseLogs() {
        assertTrue(SafeCommandExecutor.isArchivedLogPath("/var/log/messages-20260806"));
        assertTrue(SafeCommandExecutor.isArchivedLogPath("/var/log/syslog.1.gz"));
        assertFalse(SafeCommandExecutor.isArchivedLogPath("/var/log/messages"), "active log must not be purgeable");
        assertFalse(SafeCommandExecutor.isArchivedLogPath("/var/log/mysqld-20260806"), "database log must not be purgeable");
        assertFalse(SafeCommandExecutor.isArchivedLogPath("/var/log/../etc/passwd"));
        assertFalse(SafeCommandExecutor.isArchivedLogPath("/etc/nginx/nginx.conf-20260806"));
    }

    /** 装包不在运行时提权执行，只产出变更单——包脚本等价任意 root 代码，白名单收不住。 */
    @Test
    void packageInstallProducesChangeTicketInsteadOfPrivilegedExecution() {
        ToolCallResponse res = executor().execute(new ToolCallRequest(
            42L, 1L, "os.pkg.install", Map.of("pkg", "curl"), null, null));
        assertEquals("SUCCESS", res.status());
        assertEquals(Boolean.TRUE, res.normalized().get("changeTicket"));
        assertEquals(Boolean.TRUE, res.normalized().get("requiresManualExecution"));
        assertTrue(res.stdout().contains("变更单"), res.stdout());
    }

    /** lsof 的受控等价：能反查持有者，且如实标注受限账户看不到的部分。 */
    @Test
    void openByReportsHoldersAndVisibilityLimits(@TempDir Path temp) throws Exception {
        Path file = Files.writeString(temp.resolve("held.txt"), "x");
        SafeCommandExecutor executor = executor();
        try (var ignored = Files.newInputStream(file)) {
            ToolCallResponse res = executor.execute(new ToolCallRequest(
                42L, 1L, "os.file.openby", Map.of("path", file.toString()), null, null));
            assertEquals("SUCCESS", res.status());
            assertTrue(res.stdout().contains("target=" + file));
            assertNotNull(res.normalized().get("holders"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void largeFileOutputHasStableFilesAndPathsContract() {
        Map<String,Object> normalized = executor().normalize("os.disk.find_large_files",
            "527228448\t/opt/a.zip\n281674750\t/opt/b.tar.gz\n");

        var files = (java.util.List<Map<String,Object>>) normalized.get("files");
        var paths = (java.util.List<Map<String,Object>>) normalized.get("paths");
        assertEquals(2, normalized.get("count"));
        assertEquals("/opt/a.zip", files.get(0).get("path"));
        assertEquals(527228448L, files.get(0).get("size"));
        assertEquals("/opt", files.get(0).get("parentPath"));
        assertSame(files, paths);
    }

    @Test
    @SuppressWarnings("unchecked")
    void locateCanDiscoverDirectoriesWithoutInventingAFile(@TempDir Path temp) throws Exception {
        Path desktop = Files.createDirectory(temp.resolve("桌面"));
        ToolCallResponse response = executor().execute(new ToolCallRequest(
            42L, 1L, "os.file.locate",
            Map.of("path", temp.toString(), "name", "{Desktop,桌面}", "kind", "directory"),
            null, null));

        assertEquals("SUCCESS", response.status());
        Map<String,Object> normalized = response.normalized();
        var paths = (java.util.List<Map<String,Object>>) normalized.get("paths");
        assertEquals(1, paths.size());
        assertEquals(desktop.toString(), paths.get(0).get("path"));
    }

    @Test
    void locateExpandsSlashIntoSeparateAllowedRoots() {
        List<String> roots = ReflectionTestUtils.invokeMethod(
            executor(), "expandLocateRootRequests", "/");

        assertNotNull(roots);
        assertTrue(roots.size() > 1);
        assertTrue(roots.contains("/var"));
        assertTrue(roots.contains("/tmp"));
        assertTrue(roots.stream().noneMatch(root -> root.contains(",")));
    }

    @Test
    void writeReturnsExactReadBackVerification(@TempDir Path temp) throws Exception {
        Path target = temp.resolve("1.txt");
        String content = "hello world！";
        Map<String, Object> args = Map.of("path", target.toString(), "content", content, "mode", "overwrite");
        ToolCallResponse response = executor().execute(new ToolCallRequest(
            42L, 1L, "os.file.write", args,
            token(42, 9, Instant.now().getEpochSecond() + 60, "write-check", "os.file.write", args), null));

        assertEquals("SUCCESS", response.status());
        assertEquals(content, Files.readString(target));
        assertEquals(true, response.normalized().get("contentVerified"));
        assertEquals(12, response.normalized().get("contentCharacters"));
        assertEquals(14, response.normalized().get("contentUtf8Bytes"));
    }

    private String token(long runId, long approvalId, long expiresAt, String nonce, String tool, Map<String, Object> args) {
        String claims = "v2." + runId + "." + approvalId + "." + expiresAt + "." + nonce
            + "." + ExecutionTokenVerifier.encodeTool(tool) + "." + ExecutionTokenVerifier.argsHash(args);
        return claims + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(claims));
    }

    private byte[] hmac(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 复制工具：一步完成读源→写目标→回读校验，避免"复制失败仍删源文件"的半截执行。 */
    @Test
    void copyWritesTargetAndVerifiesContent(@TempDir Path temp) throws Exception {
        Path src = Files.writeString(temp.resolve("1.txt"), "hello 复制");
        Path dst = temp.resolve("2.txt");
        Map<String, Object> args = Map.of("src", src.toString(), "dst", dst.toString());
        ToolCallResponse res = executor().execute(new ToolCallRequest(
            42L, 1L, "os.file.copy", args,
            token(42, 11, Instant.now().getEpochSecond() + 60, "copy-1", "os.file.copy", args), null));

        assertEquals("SUCCESS", res.status(), res.stderr());
        assertEquals("hello 复制", Files.readString(dst));
        assertEquals(Boolean.TRUE, res.normalized().get("contentVerified"));
        assertEquals(dst.toString(), res.normalized().get("path"));
    }

    @Test
    void copyRefusesToClobberExistingTargetUnlessOverwriteRequested(@TempDir Path temp) throws Exception {
        Path src = Files.writeString(temp.resolve("1.txt"), "new");
        Path dst = Files.writeString(temp.resolve("2.txt"), "existing");
        Map<String, Object> args = Map.of("src", src.toString(), "dst", dst.toString());
        ToolCallResponse res = executor().execute(new ToolCallRequest(
            42L, 1L, "os.file.copy", args,
            token(42, 12, Instant.now().getEpochSecond() + 60, "copy-2", "os.file.copy", args), null));

        assertEquals("FAILED", res.status());
        assertTrue(res.stderr().contains("already exists"), res.stderr());
        assertEquals("existing", Files.readString(dst), "未获准覆盖时不得改动目标文件");
    }

    @Test
    void copyWithoutApprovalTokenIsBlocked(@TempDir Path temp) throws Exception {
        Path src = Files.writeString(temp.resolve("1.txt"), "x");
        ToolCallResponse res = executor().execute(new ToolCallRequest(
            42L, 1L, "os.file.copy",
            Map.of("src", src.toString(), "dst", temp.resolve("2.txt").toString()), null, null));

        assertEquals("BLOCKED", res.status());
        assertFalse(Files.exists(temp.resolve("2.txt")));
    }
}
