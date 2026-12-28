package com.mirai.whiteboard.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * ai.* 配置项：模型提供商可配置（OpenAI 兼容接口）。
 */
@ConfigurationProperties(prefix = "ai")
public record AiProperties(String baseUrl, String apiKey, String model, int timeoutSeconds) {

    public AiProperties {
        baseUrl = (baseUrl == null || baseUrl.isBlank()) ? "https://api.deepseek.com" : baseUrl;
        apiKey = apiKey == null ? "" : apiKey;
        model = (model == null || model.isBlank()) ? "deepseek-chat" : model;
        timeoutSeconds = timeoutSeconds <= 0 ? 120 : timeoutSeconds;
    }

    public boolean configured() {
        return !apiKey.isBlank();
    }
}
