package com.osagent.executor;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TemplateAndPathSecurityTest {
  @Test
  void executorRejectsMutatingTemplatesEvenIfDatabaseWasTampered() {
    assertThrows(SecurityException.class,
        () -> SafeCommandExecutor.assertTemplateCommandReadOnly(List.of("/usr/bin/rm","-f","/tmp/a")));
    assertThrows(SecurityException.class,
        () -> SafeCommandExecutor.assertTemplateCommandReadOnly(List.of("/usr/bin/systemctl","restart","nginx")));
    assertDoesNotThrow(
        () -> SafeCommandExecutor.assertTemplateCommandReadOnly(List.of("/usr/bin/systemctl","status","nginx")));
  }

  @Test
  void pathPrefixMustRespectDirectoryBoundary() {
    assertTrue(SafeCommandExecutor.pathWithin("/opt/os-agent/a","/opt/os-agent"));
    assertFalse(SafeCommandExecutor.pathWithin("/opt/os-agent-evil/a","/opt/os-agent"));
  }

  @Test
  void executorRecognisesSensitiveFiles() {
    assertTrue(SafeCommandExecutor.sensitivePath("/etc/shadow"));
    assertTrue(SafeCommandExecutor.sensitivePath("/etc/ssh/ssh_host_rsa_key"));
    assertFalse(SafeCommandExecutor.sensitivePath("/etc/nginx/nginx.conf"));
  }
}
