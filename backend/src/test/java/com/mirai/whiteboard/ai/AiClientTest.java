package com.mirai.whiteboard.ai;

import com.mirai.whiteboard.config.AiProperties;
import com.mirai.whiteboard.exception.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * AI 客户端真实 HTTP 调用测试：用 JDK 内置 HttpServer 模拟 OpenAI 兼容接口。
 */
class AiClientTest {

    private HttpServer server;
    private final AtomicReference<String> authHeader = new AtomicReference<>();
    private final AtomicReference<String> requestBody = new AtomicReference<>();
    private final AtomicInteger status = new AtomicInteger(200);
    private final AtomicInteger calls = new AtomicInteger();

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            calls.incrementAndGet();
            authHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String resp;
            int code = status.get();
            if (code == 200) {
                resp = """
                        {"id":"chatcmpl-1","object":"chat.completion","choices":[{"index":0,"message":{"role":"assistant","content":"{\\"ok\\":true,\\"items\\":[\\"a\\"]}"},"finish_reason":"stop"}]}
                        """;
            } else if (code == 429) {
                resp = "{\"error\":{\"message\":\"rate limited\"}}";
            } else {
                resp = "{\"error\":{\"message\":\"server error\"}}";
            }
            byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private AiClient client(String apiKey) {
        AiProperties props = new AiProperties(
                "http://127.0.0.1:" + server.getAddress().getPort(), apiKey, "test-model", 5);
        return new AiClient(props, JsonMapper.builder().build());
    }

    @Test
    void callsOpenAiCompatibleEndpointAndParsesContent() {
        AiClient ai = client("test-secret-key");
        String content = ai.chat(List.of(Map.of("role", "user", "content", "你好")), true);

        assertThat(content).isEqualTo("{\"ok\":true,\"items\":[\"a\"]}");
        assertThat(calls.get()).isEqualTo(1);
        assertThat(authHeader.get()).isEqualTo("Bearer test-secret-key");
        assertThat(requestBody.get())
                .contains("\"model\":\"test-model\"")
                .contains("\"response_format\":{\"type\":\"json_object\"}")
                .contains("你好");
    }

    @Test
    void mapsRateLimitAndServerErrorsToFriendlyBizException() {
        AiClient ai = client("test-secret-key");

        status.set(429);
        assertThatThrownBy(() -> ai.chat(List.of(Map.of("role", "user", "content", "x")), false))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("限流")
                .extracting("code").isEqualTo(502);

        status.set(500);
        assertThatThrownBy(() -> ai.chat(List.of(Map.of("role", "user", "content", "x")), false))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("AI 服务调用失败")
                .extracting("code").isEqualTo(502);
    }

    @Test
    void missingKeyFailsWithNotConfigured() {
        AiClient ai = client("");
        assertThat(ai.configured()).isFalse();
        assertThatThrownBy(() -> ai.chat(List.of(Map.of("role", "user", "content", "x")), false))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("AI_API_KEY")
                .extracting("code").isEqualTo(503);
        assertThat(calls.get()).isZero();
    }
}
