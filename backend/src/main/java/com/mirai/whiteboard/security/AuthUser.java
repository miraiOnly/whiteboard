package com.mirai.whiteboard.security;

/**
 * 认证通过后的当前用户（存于 SecurityContext）。
 */
public record AuthUser(Long userId, String username) {
}
