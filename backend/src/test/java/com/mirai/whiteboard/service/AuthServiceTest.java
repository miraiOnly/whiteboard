package com.mirai.whiteboard.service;

import com.mirai.whiteboard.dto.AuthDtos.AuthResponse;
import com.mirai.whiteboard.dto.AuthDtos.LoginRequest;
import com.mirai.whiteboard.dto.AuthDtos.RegisterRequest;
import com.mirai.whiteboard.entity.User;
import com.mirai.whiteboard.exception.BizException;
import com.mirai.whiteboard.mapper.UserMapper;
import com.mirai.whiteboard.security.JwtUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 认证服务单元测试：注册（含并发重复用户名兜底）、登录失败/成功、密码哈希与 Token。
 */
class AuthServiceTest {

    private final UserMapper userMapper = mock(UserMapper.class);
    private final PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
    private final JwtUtil jwtUtil = mock(JwtUtil.class);
    private AuthService service;

    @BeforeEach
    void setUp() {
        service = new AuthService(userMapper, passwordEncoder, jwtUtil);
    }

    private User user(String username) {
        User u = new User();
        u.setUserId(7L);
        u.setUsername(username);
        u.setPasswordHash("$2a$hash");
        u.setEmail(username + "@example.com");
        return u;
    }

    @Test
    void registerHashesPasswordAndReturnsToken() {
        when(userMapper.countByUsername("alice")).thenReturn(0);
        when(passwordEncoder.encode("Passw0rd!")).thenReturn("BCRYPT_HASH");
        doAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setUserId(7L);
            return 1;
        }).when(userMapper).insert(any(User.class));
        when(jwtUtil.generate(7L, "alice")).thenReturn("token-abc");

        AuthResponse resp = service.register(new RegisterRequest("alice", "Passw0rd!", " a@b.com "));

        assertThat(resp.token()).isEqualTo("token-abc");
        assertThat(resp.user().username()).isEqualTo("alice");
        assertThat(resp.user().email()).isEqualTo("a@b.com");
        verify(passwordEncoder).encode("Passw0rd!");
        org.mockito.ArgumentCaptor<User> captor = org.mockito.ArgumentCaptor.forClass(User.class);
        verify(userMapper).insert(captor.capture());
        assertThat(captor.getValue().getPasswordHash()).isEqualTo("BCRYPT_HASH");
        assertThat(captor.getValue().getEmail()).isEqualTo("a@b.com");
    }

    @Test
    void registerRejectsExistingUsernameBeforeInsert() {
        when(userMapper.countByUsername("alice")).thenReturn(1);
        assertThatThrownBy(() -> service.register(new RegisterRequest("alice", "Passw0rd!", null)))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(409);
        verify(userMapper, never()).insert(any());
    }

    @Test
    void registerMapsConcurrentDuplicateToConflict() {
        when(userMapper.countByUsername("alice")).thenReturn(0);
        when(passwordEncoder.encode(any())).thenReturn("HASH");
        when(userMapper.insert(any(User.class))).thenThrow(new DuplicateKeyException("duplicate username"));

        assertThatThrownBy(() -> service.register(new RegisterRequest("alice", "Passw0rd!", null)))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("已被注册")
                .extracting("code").isEqualTo(409);
    }

    @Test
    void loginFailsWithSameMessageForUnknownUserAndWrongPassword() {
        when(userMapper.findByUsername("nobody")).thenReturn(null);
        assertThatThrownBy(() -> service.login(new LoginRequest("nobody", "x")))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("用户名或密码错误")
                .extracting("code").isEqualTo(401);

        when(userMapper.findByUsername("alice")).thenReturn(user("alice"));
        when(passwordEncoder.matches("wrong", "$2a$hash")).thenReturn(false);
        assertThatThrownBy(() -> service.login(new LoginRequest("alice", "wrong")))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("用户名或密码错误")
                .extracting("code").isEqualTo(401);
        verify(jwtUtil, never()).generate(any(), any());
    }

    @Test
    void loginSuccessReturnsToken() {
        when(userMapper.findByUsername("alice")).thenReturn(user("alice"));
        when(passwordEncoder.matches("Passw0rd!", "$2a$hash")).thenReturn(true);
        when(jwtUtil.generate(7L, "alice")).thenReturn("token-xyz");

        AuthResponse resp = service.login(new LoginRequest(" alice ", "Passw0rd!"));

        assertThat(resp.token()).isEqualTo("token-xyz");
        assertThat(resp.user().userId()).isEqualTo(7L);
        assertThat(resp.user().username()).isEqualTo("alice");
    }

    @Test
    void meRejectsMissingUser() {
        when(userMapper.findById(99L)).thenReturn(null);
        assertThatThrownBy(() -> service.me(99L))
                .isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(401);
    }
}
