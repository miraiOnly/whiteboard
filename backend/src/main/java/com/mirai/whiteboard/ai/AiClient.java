package com.mirai.whiteboard.ai;

import com.mirai.whiteboard.config.AiProperties;
import com.mirai.whiteboard.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 大模型调用客户端：OpenAI 兼容的 /chat/completions 接口。
 * API Key 只来自服务端环境变量，不写入日志、不返回前端。
 */
@Component
public class AiClient {

    private static final Logger log = LoggerFactory.getLogger(AiClient.class);

    private final AiProperties props;
    private final JsonMapper jsonMapper;
    private final RestClient restClient;

    public AiClient(AiProperties props, JsonMapper jsonMapper) {
        this.props = props;
        this.jsonMapper = jsonMapper;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofSeconds(props.timeoutSeconds()));
        this.restClient = RestClient.builder()
                .baseUrl(props.baseUrl())
                .requestFactory(factory)
                .build();
    }

    public boolean configured() {
        return props.configured();
    }

    public String model() {
        return props.model();
    }

    public String baseUrl() {
        return props.baseUrl();
    }

    /**
     * 发起对话补全，返回模型输出的文本内容。
     *
     * @param jsonMode true 时要求模型输出 JSON（response_format=json_object）
     */
    public String chat(List<Map<String, String>> messages, boolean jsonMode) {
        if (!props.configured()) {
            throw BizException.aiNotConfigured();
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", props.model());
        body.put("messages", messages);
        body.put("temperature", 0.3);
        body.put("stream", false);
        if (jsonMode) {
            body.put("response_format", Map.of("type", "json_object"));
        }
        try {
            String responseBody = restClient.post()
                    .uri("/chat/completions")
                    .header("Authorization", "Bearer " + props.apiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            return parseContent(responseBody);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            log.warn("AI 服务返回错误: status={}, body={}", status, truncate(e.getResponseBodyAsString()));
            if (status == 429) {
                throw BizException.aiError("AI 服务限流，请稍后重试");
            }
            if (status == 401 || status == 403) {
                throw BizException.aiError("AI 服务鉴权失败，请检查服务端 AI_API_KEY 配置");
            }
            throw BizException.aiError("AI 服务调用失败（HTTP " + status + "），请稍后重试");
        } catch (RestClientException e) {
            log.warn("AI 服务连接失败: {}", e.getMessage());
            throw BizException.aiError("AI 服务连接失败或超时，请稍后重试");
        }
    }

    private String parseContent(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            throw BizException.aiError("AI 返回空响应");
        }
        try {
            JsonNode root = jsonMapper.readTree(responseBody);
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.isEmpty()) {
                log.warn("AI 响应缺少 choices: {}", truncate(responseBody));
                throw BizException.aiError("AI 返回格式异常");
            }
            JsonNode content = choices.get(0).path("message").path("content");
            if (content.isMissingNode() || content.isNull()) {
                throw BizException.aiError("AI 返回内容为空");
            }
            String text = content.asText();
            if (text == null || text.isBlank()) {
                throw BizException.aiError("AI 返回内容为空");
            }
            return text;
        } catch (JacksonException e) {
            log.warn("AI 响应解析失败: {}", truncate(responseBody));
            throw BizException.aiError("AI 返回格式异常");
        }
    }

    private static String truncate(String s) {
        if (s == null) {
            return "";
        }
        return s.length() > 500 ? s.substring(0, 500) + "…" : s;
    }
}
