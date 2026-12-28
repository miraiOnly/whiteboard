package com.mirai.whiteboard.exception;

/**
 * 业务异常：code 与 HTTP 状态码保持一致。
 */
public class BizException extends RuntimeException {

    private final int code;

    public BizException(int code, String message) {
        super(message);
        this.code = code;
    }

    public int getCode() {
        return code;
    }

    public static BizException badRequest(String message) {
        return new BizException(400, message);
    }

    public static BizException unauthorized(String message) {
        return new BizException(401, message);
    }

    public static BizException forbidden(String message) {
        return new BizException(403, message);
    }

    public static BizException notFound(String message) {
        return new BizException(404, message);
    }

    public static BizException conflict(String message) {
        return new BizException(409, message);
    }

    public static BizException tooManyRequests(String message) {
        return new BizException(429, message);
    }

    public static BizException aiError(String message) {
        return new BizException(502, message);
    }

    public static BizException aiNotConfigured() {
        return new BizException(503, "AI 服务未配置：请在服务端设置环境变量 AI_API_KEY（可选 AI_BASE_URL / AI_MODEL）后重启");
    }
}
