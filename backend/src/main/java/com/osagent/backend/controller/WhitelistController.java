package com.osagent.backend.controller;
import com.osagent.backend.common.ApiResponse;
import com.osagent.backend.service.ExecutorClient;
import org.springframework.web.bind.annotation.*;
import java.util.*;

/**
 * 执行器路径白名单管理：查看/添加/删除动态白名单规则（持久化于执行器本地，运行时即时生效）。
 */
@RestController
@RequestMapping("/tools")
public class WhitelistController {
    private final ExecutorClient executor;

    public WhitelistController(ExecutorClient executor) {
        this.executor = executor;
    }

    @GetMapping("/whitelist")
    public ApiResponse<Map<String,Object>> whitelist() {
        return ApiResponse.ok(executor.whitelistList());
    }

    @PostMapping("/whitelist")
    public ApiResponse<Map<String,Object>> whitelistAdd(@RequestBody Map<String,Object> body) {
        return ApiResponse.ok(executor.whitelistAdd(
            String.valueOf(body.getOrDefault("path","")),
            Boolean.TRUE.equals(body.getOrDefault("write", false))));
    }

    @DeleteMapping("/whitelist")
    public ApiResponse<Map<String,Object>> whitelistRemove(@RequestParam String path) {
        return ApiResponse.ok(executor.whitelistRemove(path));
    }
}
