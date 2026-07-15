package com.osagent.executor;
import jakarta.validation.constraints.*;import java.util.Map;
public record ToolCallRequest(@NotNull Long runId,@NotNull Long nodeId,@NotBlank String toolName,Map<String,Object> args,String executionToken,String template) {}
