package com.mirai.whiteboard;

import com.mirai.whiteboard.entity.User;
import com.mirai.whiteboard.mapper.UserMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 认证接口测试：注册、登录、当前用户、未授权访问、密码安全存储。
 */
class AuthApiTest extends ApiTestBase {

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    void registerLoginAndMeFlow() throws Exception {
        String username = unique("auth");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("password", "Passw0rd!");
        body.put("email", username + "@example.com");

        MvcResult reg = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.token").isNotEmpty())
                .andExpect(jsonPath("$.data.user.username").value(username))
                .andReturn();

        JsonNode regNode = readJson(reg);
        String token = regNode.path("data").path("token").asText();
        // 响应中不能出现密码或密码哈希
        assertThat(reg.getResponse().getContentAsString()).doesNotContain("passwordHash").doesNotContain("Passw0rd!");

        // 数据库中的密码必须是 BCrypt 哈希
        User saved = userMapper.findByUsername(username);
        assertThat(saved).isNotNull();
        assertThat(saved.getPasswordHash()).startsWith("$2");
        assertThat(saved.getPasswordHash()).isNotEqualTo("Passw0rd!");
        assertThat(passwordEncoder.matches("Passw0rd!", saved.getPasswordHash())).isTrue();

        // 登录
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("username", username, "password", "Passw0rd!"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token").isNotEmpty());

        // 错误密码
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("username", username, "password", "wrong-pass"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));

        // 当前用户
        mockMvc.perform(get("/api/auth/me").header("Authorization", auth(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value(username));

        // 未登录访问受保护接口
        mockMvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/boards")).andExpect(status().isUnauthorized());

        // 无效 Token
        mockMvc.perform(get("/api/boards").header("Authorization", "Bearer invalid.token.value"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void duplicateUsernameAndValidation() throws Exception {
        String username = unique("dup");
        register(username);

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("username", username, "password", "Passw0rd!"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("username", "x", "password", "Passw0rd!"))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("username", unique("short"), "password", "123"))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("username", "no_such_user_xyz", "password", "Passw0rd!"))))
                .andExpect(status().isUnauthorized());
    }
}
