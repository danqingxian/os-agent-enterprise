package com.osagent.backend.service;

import com.osagent.backend.controller.ToolPolicyController;
import com.osagent.backend.model.Enums.RunStatus;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SecurityInvariantTest {
  @Test
  void customTemplatesCannotSmuggleStateChanges() {
    assertThrows(RuntimeException.class, () -> ToolPolicyController.validateTemplate("rm -f {path}"));
    assertThrows(RuntimeException.class, () -> ToolPolicyController.validateTemplate("chmod 777 {path}"));
    assertThrows(RuntimeException.class, () -> ToolPolicyController.validateTemplate("systemctl restart nginx"));
    assertDoesNotThrow(() -> ToolPolicyController.validateTemplate("systemctl status nginx"));
    assertDoesNotThrow(() -> ToolPolicyController.validateTemplate("cat /etc/os-release"));
  }

  @Test
  void sensitivePathsAreBlockedEvenWhenNestedInArguments() {
    assertTrue(SafetyGatewayService.containsSensitivePath(Map.of("target", Map.of("path", "/etc/shadow"))));
    assertTrue(SafetyGatewayService.containsSensitivePath(Map.of("files", List.of("/srv/a", "/etc/ssh/ssh_host_rsa_key"))));
    assertFalse(SafetyGatewayService.containsSensitivePath(Map.of("path", "/etc/nginx/nginx.conf")));
  }

  @Test
  void registryDerivedChangeFlagOverridesWrongPlannerLabel() {
    List<Map<String,Object>> evidence = List.of(
        Map.of("type","observe","change",false,"result",Map.of("status","SUCCESS")),
        Map.of("type","observe","change",true,"result",Map.of("status","FAILED")));
    assertEquals(RunStatus.FAILED, AgentService.toolExecutionStatus(evidence));
  }
}
