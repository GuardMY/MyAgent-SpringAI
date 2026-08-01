package com.myagent.plugin.auth;

import com.myagent.dao.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 认证控制器 — 预留扩展
 *
 * 支持：
 * - 用户名密码登录
 * - Token刷新
 * - 登出
 * - 获取当前用户信息
 */
@Slf4j
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
public class AuthController {

    private final JwtTokenProvider jwtTokenProvider;

    /**
     * 登录
     */
    @PostMapping("/login")
    public ApiResponse<Map<String, Object>> login(@RequestBody Map<String, String> body) {
        String username = body.get("username");
        String password = body.get("password");

        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            return ApiResponse.error(400, "用户名和密码不能为空");
        }

        // 预留: 实际应通过UserService验证用户名密码
        // 这里使用简单模拟
        if (!"admin".equals(username) || !"admin123".equals(password)) {
            return ApiResponse.error(401, "用户名或密码错误");
        }

        String userId = "user_" + username;
        String accessToken = jwtTokenProvider.generateAccessToken(userId, username,
                Map.of("role", "admin"));
        String refreshToken = jwtTokenProvider.generateRefreshToken(userId, username);

        log.info("User logged in: {}", username);

        return ApiResponse.success(Map.of(
                "accessToken", accessToken,
                "refreshToken", refreshToken,
                "tokenType", "Bearer",
                "expiresIn", 3600,
                "username", username,
                "userId", userId
        ));
    }

    /**
     * 刷新Token
     */
    @PostMapping("/refresh")
    public ApiResponse<Map<String, Object>> refreshToken(@RequestBody Map<String, String> body) {
        String refreshToken = body.get("refreshToken");
        if (refreshToken == null || refreshToken.isBlank()) {
            return ApiResponse.error(400, "Refresh token不能为空");
        }

        if (!jwtTokenProvider.validateToken(refreshToken)) {
            return ApiResponse.error(401, "Refresh token无效或已过期");
        }

        String userId = jwtTokenProvider.getUserId(refreshToken);
        String username = jwtTokenProvider.getUsername(refreshToken);

        String newAccessToken = jwtTokenProvider.generateAccessToken(userId, username,
                Map.of("role", "user"));

        return ApiResponse.success(Map.of(
                "accessToken", newAccessToken,
                "tokenType", "Bearer",
                "expiresIn", 3600
        ));
    }

    /**
     * 获取当前用户信息
     */
    @GetMapping("/me")
    public ApiResponse<Map<String, Object>> getCurrentUser(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return ApiResponse.error(401, "未提供有效的认证Token");
        }

        String token = authHeader.substring(7);
        if (!jwtTokenProvider.validateToken(token)) {
            return ApiResponse.error(401, "Token无效或已过期");
        }

        Map<String, Object> claims = jwtTokenProvider.getClaims(token);
        return ApiResponse.success(Map.of(
                "userId", jwtTokenProvider.getUserId(token),
                "username", jwtTokenProvider.getUsername(token),
                "claims", claims
        ));
    }

    /**
     * 登出 (客户端删除Token即可，服务端可选Token黑名单)
     */
    @PostMapping("/logout")
    public ApiResponse<Void> logout() {
        // 预留: 将Token加入黑名单(Redis)
        log.info("User logged out");
        return ApiResponse.success();
    }
}
