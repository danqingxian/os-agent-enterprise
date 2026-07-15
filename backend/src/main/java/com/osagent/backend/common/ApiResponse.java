package com.osagent.backend.common;

public record ApiResponse<T>(String code, String message, T data, String traceId) {
    public static <T> ApiResponse<T> ok(T data) { return new ApiResponse<>("0", "success", data, Trace.traceId()); }
    public static <T> ApiResponse<T> fail(String code, String message) { return new ApiResponse<>(code, message, null, Trace.traceId()); }
}
