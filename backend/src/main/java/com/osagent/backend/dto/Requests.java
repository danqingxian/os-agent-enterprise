package com.osagent.backend.dto;
import jakarta.validation.constraints.*;
import java.util.Map;

public class Requests {
    public record LoginRequest(@NotBlank String username, @NotBlank String password) {}
    public record LoginResponse(String token, Long userId, String username, String displayName, java.util.List<String> roles, java.util.List<String> permissions, String avatarUrl) {}
    public record CreateSessionRequest(@NotNull Long nodeId, String title, String modelName) {}
    public record SendMessageRequest(@NotNull Long sessionId, @NotBlank String content, Boolean dryRunPreferred, Boolean useKnowledge, String kbContext) {}
    public record CreateUserRequest(@NotBlank String username, @NotBlank String password, String displayName, java.util.List<String> roles, String email, String phone) {}
    public record UpdateUserStatusRequest(@NotBlank String status) {}
    public record ToolDryRunRequest(@NotBlank String toolName, Map<String,Object> args, Long nodeId) {}
    public record ApprovalDecisionRequest(@NotBlank String comment) {}
    public record PolicyTestRequest(@NotBlank String input, String toolName, Map<String,Object> args) {}
    public record KnowledgeUploadRequest(@NotBlank String title, String source, String version, Long kbId) {}
    public record SettingRequest(@NotBlank String key, @NotBlank String value) {}
    public record AddModelRequest(@NotBlank String name, @NotBlank String provider, String baseUrl, String apiKey, Integer contextWindow) {}
    public record UpdateModelRequest(String provider, String baseUrl, String apiKey, Integer contextWindow, Boolean enabled) {}
}
