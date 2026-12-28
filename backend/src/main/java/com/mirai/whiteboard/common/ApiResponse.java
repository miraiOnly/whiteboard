package com.mirai.whiteboard.common;

/**
 * 统一 API 响应格式：{code, message, data}
 * code=0 表示成功；非 0 表示业务错误（与 HTTP 状态码一致）。
 */
public record ApiResponse<T>(int code, String message, T data) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(0, "success", data);
    }

    public static ApiResponse<Void> ok() {
        return new ApiResponse<>(0, "success", null);
    }

    public static <T> ApiResponse<T> error(int code, String message) {
        return new ApiResponse<>(code, message, null);
    }
}
