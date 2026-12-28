package com.mirai.whiteboard.security;

import com.mirai.whiteboard.exception.BizException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 从 SecurityContext 读取当前用户。
 */
public final class SecurityUtil {

    private SecurityUtil() {
    }

    public static AuthUser currentUser() {
        AuthUser user = currentUserOrNull();
        if (user == null) {
            throw BizException.unauthorized("未登录或登录已过期");
        }
        return user;
    }

    public static AuthUser currentUserOrNull() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AuthUser user) {
            return user;
        }
        return null;
    }
}
