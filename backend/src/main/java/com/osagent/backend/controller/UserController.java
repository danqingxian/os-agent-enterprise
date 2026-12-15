package com.osagent.backend.controller;
import com.osagent.backend.common.ApiResponse;
import com.osagent.backend.dto.Requests.*;
import com.osagent.backend.security.UserPrincipal;
import com.osagent.backend.service.MinioService;
import com.osagent.backend.service.UserService;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.util.*;

@RestController
@RequestMapping("/users")
public class UserController {
    private final UserService users;
    private final MinioService minio;

    public UserController(UserService users, MinioService minio) {
        this.users = users;
        this.minio = minio;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list() {
        return ApiResponse.ok(users.users());
    }

    /** 当前登录用户个人资料（含角色） */
    @GetMapping("/me")
    public ApiResponse<Map<String, Object>> me() {
        UserPrincipal principal = (UserPrincipal) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        return ApiResponse.ok(users.profile(principal.id()));
    }

    /** 修改当前登录用户个人资料：姓名/邮箱/手机号 */
    @PutMapping("/me")
    public ApiResponse<Map<String, Object>> updateMe(@RequestBody Map<String, String> body) {
        UserPrincipal principal = (UserPrincipal) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        return ApiResponse.ok(users.updateProfile(principal.id(), body.get("name"), body.get("email"), body.get("phone")));
    }

    /** 上传当前登录用户头像到 MinIO */
    @PostMapping("/me/avatar")
    public ApiResponse<Map<String, Object>> uploadAvatar(@RequestParam("file") MultipartFile file) throws Exception {
        if (file == null || file.isEmpty()) throw new IllegalArgumentException("请选择头像图片");
        if (file.getSize() > 2 * 1024 * 1024) throw new IllegalArgumentException("头像图片不能超过 2MB");
        String ct = file.getContentType();
        if (ct == null || !ct.startsWith("image/")) throw new IllegalArgumentException("只支持图片格式");
        UserPrincipal principal = (UserPrincipal) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        String name = file.getOriginalFilename() == null ? "avatar" : file.getOriginalFilename().replaceAll("[^a-zA-Z0-9._-]", "_");
        String objectName = minio.uploadAvatar(name, file.getInputStream(), file.getSize(), ct);
        return ApiResponse.ok(users.updateAvatar(principal.id(), objectName));
    }

    /** 读取用户头像图片字节（供 <img>/axios blob 展示） */
    @GetMapping("/{id}/avatar")
    public ResponseEntity<byte[]> avatar(@PathVariable Long id) throws Exception {
        String objectName = users.avatar(id);
        if (objectName == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(contentTypeOf(objectName)))
                .body(minio.downloadBytes(objectName));
    }

    private String contentTypeOf(String objectName) {
        String lower = objectName.toLowerCase();
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".bmp")) return "image/bmp";
        return "image/png";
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

    /** 修改当前登录用户密码：校验旧密码后更新 */
    @PostMapping("/password")
    public ApiResponse<Void> changePassword(@RequestBody Map<String, String> body) {
        String oldPassword = body.get("oldPassword");
        String newPassword = body.get("newPassword");
        if (oldPassword == null || oldPassword.isBlank()) throw new IllegalArgumentException("请填写旧密码");
        if (newPassword == null || newPassword.length() < 6) throw new IllegalArgumentException("新密码长度不能少于6位");
        UserPrincipal principal = (UserPrincipal) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        users.changePassword(principal.id(), oldPassword, newPassword);
        return ApiResponse.ok(null);
    }
}