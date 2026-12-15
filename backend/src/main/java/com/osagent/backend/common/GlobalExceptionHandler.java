package com.osagent.backend.common;

import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler({IllegalArgumentException.class, ConstraintViolationException.class, MethodArgumentNotValidException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> badRequest(Exception e) {
        log.warn("参数错误: {}", e.getMessage());
        return ApiResponse.fail("400", e.getMessage());
    }

    /**
     * 显式携带状态码与原因的业务拒绝（如"命令模板只能是只读命令"）。
     *
     * 不加这个处理器，ResponseStatusException 会落到下面的兜底 Exception 分支，
     * 前端只能看到"服务内部错误"——拒绝的**理由**丢了，用户不知道该怎么改。
     */
    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    public org.springframework.http.ResponseEntity<ApiResponse<Void>> statusException(
            org.springframework.web.server.ResponseStatusException e) {
        String reason = e.getReason() == null || e.getReason().isBlank() ? "请求被拒绝" : e.getReason();
        log.warn("业务拒绝({}): {}", e.getStatusCode().value(), reason);
        return org.springframework.http.ResponseEntity.status(e.getStatusCode())
            .body(ApiResponse.fail(String.valueOf(e.getStatusCode().value()), reason));
    }

    @ExceptionHandler({SecurityException.class, org.springframework.security.access.AccessDeniedException.class})
    @ResponseStatus(HttpStatus.FORBIDDEN)
    public ApiResponse<Void> forbidden(RuntimeException e) {
        log.warn("安全异常: {}", e.getMessage());
        return ApiResponse.fail("403", e.getMessage());
    }

    @ExceptionHandler(java.util.NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ApiResponse<Void> notFound(java.util.NoSuchElementException e) {
        log.debug("资源不存在: {}", e.getMessage());  // 404 是正常业务场景，降为 debug
        return ApiResponse.fail("404", "资源不存在");
    }

    @ExceptionHandler(IllegalStateException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ApiResponse<Void> conflict(IllegalStateException e) {
        log.warn("状态冲突: {}", e.getMessage());
        return ApiResponse.fail("409", e.getMessage());
    }

    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public ApiResponse<Void> error(Exception e, jakarta.servlet.http.HttpServletResponse response) {
        if (response.isCommitted()) {
            log.debug("响应已提交，跳过异常处理: {}", e.getMessage());
            return null;
        }
        log.error("未处理的异常: {} - {}", e.getClass().getSimpleName(), e.getMessage(), e);
        return ApiResponse.fail("500", "服务内部错误");
    }
}
