package com.mirai.whiteboard;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * API 集成测试基类：真实 Spring 上下文 + MySQL 测试库(whiteboard_test) + MockMvc(含 Security 过滤器)。
 * 不依赖 Boot 4 的测试自动配置注解，避免包路径变动问题。
 */
@SpringBootTest
@ActiveProfiles("test")
public abstract class ApiTestBase {

    @Autowired
    protected WebApplicationContext webApplicationContext;

    @Autowired
    protected JsonMapper jsonMapper;

    protected MockMvc mockMvc;

    @BeforeEach
    void setUpMockMvc() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(SecurityMockMvcConfigurers.springSecurity())
                .build();
    }

    protected static String unique(String prefix) {
        return prefix + "_" + Long.toString(System.nanoTime() % 100000000L, 36);
    }

    protected String toJson(Object value) {
        return jsonMapper.writeValueAsString(value);
    }

    protected JsonNode readJson(MvcResult result) throws Exception {
        return jsonMapper.readTree(result.getResponse().getContentAsString());
    }

    protected String register(String username) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("password", "Passw0rd!");
        MvcResult result = mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .post("/api/auth/register")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(toJson(body)))
                .andReturn();
        JsonNode node = readJson(result);
        return node.path("data").path("token").asText();
    }

    protected String auth(String token) {
        return "Bearer " + token;
    }
}
