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

    @ExceptionHandler(SecurityException.class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    public ApiResponse<Void> forbidden(SecurityException e) {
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
