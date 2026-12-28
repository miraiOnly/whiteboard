package com.mirai.whiteboard.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public class AuthDtos {

    public record RegisterRequest(
            @NotBlank(message = "用户名不能为空")
            @Pattern(regexp = "^[\\w\\u4e00-\\u9fa5]{2,20}$", message = "用户名需为 2-20 位字母、数字、下划线或中文")
            String username,
            @NotBlank(message = "密码不能为空")
            @Size(min = 6, max = 64, message = "密码长度需为 6-64 位")
            String password,
            @Email(message = "邮箱格式不正确")
            String email) {
    }

    public record LoginRequest(
            @NotBlank(message = "用户名不能为空") String username,
            @NotBlank(message = "密码不能为空") String password) {
    }

    public record UserInfo(Long userId, String username, String email, String createdAt) {
    }

    public record AuthResponse(String token, UserInfo user) {
    }
}
