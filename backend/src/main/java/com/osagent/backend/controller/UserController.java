package com.osagent.backend.controller;
import com.osagent.backend.common.ApiResponse;
import com.osagent.backend.dto.Requests.*;
import com.osagent.backend.service.UserService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/users")
public class UserController {
    private final UserService users;

    public UserController(UserService users) {
        this.users = users;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list() {
        return ApiResponse.ok(users.users());
    }

    @PostMapping
    @PreAuthorize("hasAuthority('user:manage')")
    public ApiResponse<Map<String, Object>> create(@Valid @RequestBody CreateUserRequest r) {
        return ApiResponse.ok(users.create(r));
    }

    @PutMapping
    @PreAuthorize("hasAuthority('user:manage')")
    public ApiResponse<Map<String, Object>> update(@RequestBody Map<String, Object> body) {
        return ApiResponse.ok(users.update(body));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('user:manage')")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        users.delete(id);
        return ApiResponse.ok(null);
    }

    @PostMapping("/{id}/toggle")
    @PreAuthorize("hasAuthority('user:manage')")
    public ApiResponse<Map<String, Object>> toggle(@PathVariable Long id) {
        return ApiResponse.ok(users.toggle(id));
    }
}