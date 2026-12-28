package com.mirai.whiteboard.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * app.* 配置项（application.properties / 环境变量）。
 */
@ConfigurationProperties(prefix = "app")
public record AppProperties(Jwt jwt) {

    public AppProperties {
        jwt = jwt == null ? new Jwt("", 7) : jwt;
    }

    public record Jwt(String secret, int expireDays) {
        public Jwt {
            secret = secret == null ? "" : secret;
            expireDays = expireDays <= 0 ? 7 : expireDays;
        }
    }
}
