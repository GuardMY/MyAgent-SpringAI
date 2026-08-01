package com.myagent.plugin.auth;

import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 用户服务 — 预留扩展
 *
 * 功能：
 * - 用户注册
 * - 用户查询
 * - 密码加密
 */
@Slf4j
@Service
public class UserService {

    private final PasswordEncoder passwordEncoder;

    /** 预留: 内存用户存储 (后续替换为数据库) */
    private final Map<String, UserInfo> userStore = new ConcurrentHashMap<>();

    public UserService(PasswordEncoder passwordEncoder) {
        this.passwordEncoder = passwordEncoder;
        // 预置默认用户
        userStore.put("admin", new UserInfo(
                "user_admin", "admin",
                passwordEncoder.encode("admin123"),
                "admin", "系统管理员"
        ));
    }

    /**
     * 注册新用户
     */
    public UserInfo register(String username, String password, String nickname) {
        if (userStore.containsKey(username)) {
            throw new IllegalArgumentException("用户名已存在: " + username);
        }

        UserInfo user = new UserInfo(
                "user_" + username,
                username,
                passwordEncoder.encode(password),
                "user",
                nickname != null ? nickname : username
        );
        userStore.put(username, user);
        log.info("User registered: {}", username);
        return user;
    }

    /**
     * 通过用户名查询
     */
    public UserInfo findByUsername(String username) {
        return userStore.get(username);
    }

    /**
     * 验证密码
     */
    public boolean verifyPassword(String rawPassword, String encodedPassword) {
        return passwordEncoder.matches(rawPassword, encodedPassword);
    }

    /**
     * 用户信息
     */
    public record UserInfo(String userId, String username,
                            String encodedPassword, String role, String nickname) {
        /** 返回不包含密码的安全副本 */
        public Map<String, Object> toSafeMap() {
            return Map.of(
                    "userId", userId,
                    "username", username,
                    "role", role,
                    "nickname", nickname
            );
        }
    }
}
