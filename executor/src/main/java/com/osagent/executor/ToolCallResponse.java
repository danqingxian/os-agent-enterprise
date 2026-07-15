package com.osagent.executor;
import java.util.Map;
public record ToolCallResponse(String status,int exitCode,String stdout,String stderr,long durationMs,Map<String,Object> normalized) {}
