package com.mirai.whiteboard.websocket;

import com.mirai.whiteboard.security.JwtUtil;
import io.jsonwebtoken.Claims;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Map;

/**
 * WebSocket 握手拦截器：从 ?token=<JWT> 解析用户（未登录则作为匿名游客，只读）。
 * Token 无效时不拒绝握手，而是在后续 join 时按匿名/无权限处理，便于前端拿到明确错误。
 */
@Component
public class AuthHandshakeInterceptor implements HandshakeInterceptor {

    private static final Logger log = LoggerFactory.getLogger(AuthHandshakeInterceptor.class);

    private final JwtUtil jwtUtil;

    public AuthHandshakeInterceptor(JwtUtil jwtUtil) {
        this.jwtUtil = jwtUtil;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        String token = UriComponentsBuilder.fromUri(request.getURI()).build()
                .getQueryParams().getFirst("token");
        if (token != null && !token.isBlank()) {
            try {
                Claims claims = jwtUtil.parse(token);
                attributes.put("userId", claims.get("uid", Long.class));
                attributes.put("username", claims.getSubject());
            } catch (Exception e) {
                log.debug("WebSocket 握手 Token 无效，按匿名处理");
            }
        }
        attributes.put("ip", request.getRemoteAddress() == null ? "" : request.getRemoteAddress().toString());
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
        // no-op
    }
}
