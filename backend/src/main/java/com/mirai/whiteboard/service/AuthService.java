package com.mirai.whiteboard.service;

import com.mirai.whiteboard.dto.AuthDtos.AuthResponse;
import com.mirai.whiteboard.dto.AuthDtos.LoginRequest;
import com.mirai.whiteboard.dto.AuthDtos.RegisterRequest;
import com.mirai.whiteboard.dto.AuthDtos.UserInfo;
import com.mirai.whiteboard.entity.User;
import com.mirai.whiteboard.exception.BizException;
import com.mirai.whiteboard.mapper.UserMapper;
import com.mirai.whiteboard.security.JwtUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.format.DateTimeFormatter;

/**
 * 用户注册 / 登录 / 信息查询。
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;

    public AuthService(UserMapper userMapper, PasswordEncoder passwordEncoder, JwtUtil jwtUtil) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
        this.jwtUtil = jwtUtil;
    }

    @Transactional
    public AuthResponse register(RegisterRequest req) {
        String username = req.username().trim();
        if (userMapper.countByUsername(username) > 0) {
            throw BizException.conflict("用户名已被注册");
        }
        User user = new User();
        user.setUsername(username);
        user.setPasswordHash(passwordEncoder.encode(req.password()));
        user.setEmail(req.email() == null || req.email().isBlank() ? null : req.email().trim());
        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException e) {
            // 并发注册同名用户时唯一约束兜底，返回与预检查一致的 409
            throw BizException.conflict("用户名已被注册");
        }
        log.info("新用户注册: userId={}, username={}", user.getUserId(), user.getUsername());
        return buildAuthResponse(user);
    }

    public AuthResponse login(LoginRequest req) {
        User user = userMapper.findByUsername(req.username().trim());
        if (user == null || !passwordEncoder.matches(req.password(), user.getPasswordHash())) {
            // 不区分“用户不存在”与“密码错误”，防止用户名枚举
            throw BizException.unauthorized("用户名或密码错误");
        }
        log.info("用户登录: userId={}, username={}", user.getUserId(), user.getUsername());
        return buildAuthResponse(user);
    }

    public UserInfo me(Long userId) {
        User user = userMapper.findById(userId);
        if (user == null) {
            throw BizException.unauthorized("用户不存在或已注销");
        }
        return toInfo(user);
    }

    public UserInfo findByUsername(String username) {
        User user = userMapper.findByUsername(username);
        if (user == null) {
            throw BizException.notFound("用户不存在：" + username);
        }
        return toInfo(user);
    }

    private AuthResponse buildAuthResponse(User user) {
        String token = jwtUtil.generate(user.getUserId(), user.getUsername());
        return new AuthResponse(token, toInfo(user));
    }

    private static UserInfo toInfo(User user) {
        return new UserInfo(user.getUserId(), user.getUsername(), user.getEmail(),
                user.getCreatedAt() == null ? null : FMT.format(user.getCreatedAt()));
    }
}
