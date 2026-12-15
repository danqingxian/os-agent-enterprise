package com.osagent.backend.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 安全工具类
 * 提供获取当前登录用户信息的方法
 */
public class SecurityUtil {

    /**
     * 获取当前登录用户
     * @return UserPrincipal
     * @throws SecurityException 如果用户未登录
     */
    public static UserPrincipal user() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        if (authentication == null) {
            throw new SecurityException("用户未登录");
        }

        Object principal = authentication.getPrincipal();

        if (principal instanceof UserPrincipal up) {
            return up;
        }

        // principal 为 "anonymousUser" 或其他匿名用户时抛出异常
        throw new SecurityException("用户未登录");
    }

    /**
     * 获取当前登录用户的ID
     * @return 用户ID
     * @throws SecurityException 如果用户未登录
     */
    public static Long userId() {
        return user().id();
    }

    /**
     * 检查当前是否有用户登录
     * @return true 如果已登录，false 否则
     */
    public static boolean isAuthenticated() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        if (authentication == null) {
            return false;
        }

        Object principal = authentication.getPrincipal();
        return principal instanceof UserPrincipal;
    }

    /**
     * 检查当前用户是否拥有指定权限码
     * @param perm 权限码，如 tool:exec:change
     */
    public static boolean hasPerm(String perm) {
        return user().getAuthorities().stream()
            .anyMatch(a -> perm.equals(a.getAuthority()));
    }

    /**
     * 检查当前用户是否可调用变更类工具（删除/修改/重启/安装）
     */
    public static boolean canExecChange() {
        return hasPerm("tool:exec:change");
    }

    /**
     * 检查当前用户是否可调用只读工具
     */
    public static boolean canExecRead() {
        return hasPerm("tool:exec:read");
    }
}
