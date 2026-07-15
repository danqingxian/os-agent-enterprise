package com.osagent.backend.controller;
import com.osagent.backend.common.ApiResponse;import com.osagent.backend.dto.Requests.*;import com.osagent.backend.service.UserService;import jakarta.validation.Valid;import org.springframework.web.bind.annotation.*;
@RestController @RequestMapping("/auth")
public class AuthController { private final UserService users; public AuthController(UserService users){this.users=users;} @PostMapping("/login") public ApiResponse<LoginResponse> login(@Valid @RequestBody LoginRequest r){ return ApiResponse.ok(users.login(r)); } }
