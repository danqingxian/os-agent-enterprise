package com.osagent.backend.service;

import com.osagent.backend.model.Enums.RunStatus;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AgentServiceOutcomeTest {
  @Test
  void optionalReadonlyFailureDoesNotDiscardSuccessfulDiagnosis() {
    List<Map<String,Object>> evidence = List.of(
        evidence("observe", "SUCCESS"),
        evidence("observe", "FAILED"));
    assertEquals(RunStatus.SUCCESS, AgentService.toolExecutionStatus(evidence));
  }

  @Test
  void allReadonlyCallsFailedStillFailsTask() {
    assertEquals(
        RunStatus.FAILED,
        AgentService.toolExecutionStatus(List.of(evidence("observe", "FAILED"))));
  }

  @Test
  void failedChangeCallIsAlwaysFatal() {
    assertEquals(
        RunStatus.FAILED,
        AgentService.toolExecutionStatus(List.of(
            evidence("observe", "SUCCESS"),
            evidence("change", "FAILED"))));
  }

  @Test
  void archivedLogDeleteIsRoutedToApprovalInsteadOfPermanentBlock() {
    Map<String,Object> blocked = Map.of(
        "decision", "BLOCK", "riskLevel", "HIGH", "reason", "system log");
    List<Map<String,Object>> plan = List.of(Map.of(
        "id", "s2", "type", "change", "tool", "os.file.delete",
        "args", Map.of("path", "/var/log/messages-20260806")));

    Map<String,Object> normalized = AgentService.normalizePlanSafetyDecision(blocked, plan);
    assertEquals("APPROVAL_REQUIRED", normalized.get("decision"));
    assertEquals("HIGH", normalized.get("riskLevel"));
  }

  @Test
  void activeOrSensitiveFilesRemainBlocked() {
    Map<String,Object> blocked = Map.of("decision", "BLOCK", "riskLevel", "CRITICAL");
    List<Map<String,Object>> activeLog = List.of(Map.of(
        "type", "change", "tool", "os.file.delete",
        "args", Map.of("path", "/var/log/messages")));
    List<Map<String,Object>> sensitive = List.of(Map.of(
        "type", "change", "tool", "os.file.delete",
        "args", Map.of("path", "/etc/passwd")));

    assertEquals("BLOCK", AgentService.normalizePlanSafetyDecision(blocked, activeLog).get("decision"));
    assertEquals("BLOCK", AgentService.normalizePlanSafetyDecision(blocked, sensitive).get("decision"));
  }

  @Test
  void resolvedApprovalSnapshotDeduplicatesReferenceAndLiteralForSameTarget() {
    Map<String,Object> observe = Map.of(
        "id", "s1", "type", "observe", "tool", "os.file.info");
    Map<String,Object> fromReference = Map.of(
        "id", "s2", "type", "change", "tool", "os.file.delete",
        "approvedArgsHash", "same-target-hash",
        "args", Map.of("path", Map.of("$ref", "s1.path")));
    Map<String,Object> fromLiteral = Map.of(
        "id", "s3", "type", "change", "tool", "os.file.delete",
        "approvedArgsHash", "same-target-hash",
        "args", Map.of("path", "/var/log/messages-20260806"));

    List<Map<String,Object>> normalized = AgentService.deduplicateResolvedApprovalSteps(
        List.of(observe, fromReference, fromLiteral));
    assertEquals(2, normalized.size());
    assertEquals("s2", normalized.get(1).get("id"));
  }

  private Map<String,Object> evidence(String type, String status) {
    return Map.of("type", type, "result", Map.of("status", status));
  }
}
