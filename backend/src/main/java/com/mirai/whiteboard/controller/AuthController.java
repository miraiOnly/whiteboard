package com.mirai.whiteboard.controller;

import com.mirai.whiteboard.common.ApiResponse;
import com.mirai.whiteboard.dto.AuthDtos.AuthResponse;
import com.mirai.whiteboard.dto.AuthDtos.LoginRequest;
import com.mirai.whiteboard.dto.AuthDtos.RegisterRequest;
import com.mirai.whiteboard.dto.AuthDtos.UserInfo;
import com.mirai.whiteboard.security.AuthUser;
import com.mirai.whiteboard.security.SecurityUtil;
import com.mirai.whiteboard.service.AuthService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/register")
    public ApiResponse<AuthResponse> register(@Valid @RequestBody RegisterRequest req) {
        return ApiResponse.ok(authService.register(req));
    }

    @PostMapping("/login")
    public ApiResponse<AuthResponse> login(@Valid @RequestBody LoginRequest req) {
        return ApiResponse.ok(authService.login(req));
    }

    @GetMapping("/me")
    public ApiResponse<UserInfo> me() {
        AuthUser user = SecurityUtil.currentUser();
        return ApiResponse.ok(authService.me(user.userId()));
    }

    /**
     * 无状态 JWT 的退出：客户端丢弃 Token 即可；服务端返回成功。
     */
    @PostMapping("/logout")
    public ApiResponse<Void> logout() {
        SecurityUtil.currentUser();
        return ApiResponse.ok();
    }
}
