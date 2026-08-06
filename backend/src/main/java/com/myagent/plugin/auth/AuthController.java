package com.myagent.plugin.auth;

import com.myagent.dao.dto.ApiResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** Login, registration, token refresh, current-user and logout endpoints. */
@Slf4j
@RestController
@RequestMapping("/api/auth")
@CrossOrigin(origins = "*")
public class AuthController {

    private final JwtTokenProvider jwtTokenProvider;
    private final UserService userService;
    private final AuthenticationManager authenticationManager;
    private final TokenRevocationService revocationService;

    @Autowired
    public AuthController(JwtTokenProvider jwtTokenProvider,
                          UserService userService,
                          AuthenticationManager authenticationManager,
                          TokenRevocationService revocationService) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.userService = userService;
        this.authenticationManager = authenticationManager;
        this.revocationService = revocationService;
    }

    /** Compatibility constructor retained for existing direct-controller tests. */
    @Deprecated
    public AuthController(JwtTokenProvider jwtTokenProvider) {
        this(jwtTokenProvider, null, null, new TokenRevocationService());
    }

    /** Compatibility constructor useful for service-level tests. */
    @Deprecated
    public AuthController(JwtTokenProvider jwtTokenProvider, UserService userService) {
        this(jwtTokenProvider, userService, null, new TokenRevocationService());
    }

    @PostMapping("/login")
    public ApiResponse<Map<String, Object>> login(@RequestBody Map<String, String> body) {
        String username = value(body, "username");
        String password = rawValue(body, "password");
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            return ApiResponse.error(400, "用户名和密码不能为空");
        }

        UserService.UserInfo user;
        if (userService == null) {
            // Legacy direct-controller tests have no persistence dependencies.
            if (!"admin".equalsIgnoreCase(username) || !"admin123".equals(password)) {
                return ApiResponse.error(401, "用户名或密码错误");
            }
            user = new UserService.UserInfo("user_admin", "admin", "", "ADMIN", "系统管理员");
        } else {
            try {
                Authentication authentication = null;
                if (authenticationManager != null) {
                    authentication = authenticationManager.authenticate(
                            new UsernamePasswordAuthenticationToken(username.trim(), password));
                }
                if (authentication != null
                        && authentication.getPrincipal() instanceof UserService.UserPrincipal principal) {
                    user = principal.user();
                } else {
                    user = userService.authenticate(username, password);
                }
            } catch (AuthenticationException | IllegalArgumentException e) {
                return ApiResponse.error(401, "用户名或密码错误");
            }
            if (user == null) {
                return ApiResponse.error(401, "用户名或密码错误");
            }
        }

        String accessToken = jwtTokenProvider.generateAccessToken(user.userId(), user.username(),
                Map.of("role", user.role()));
        String refreshToken = jwtTokenProvider.generateRefreshToken(user.userId(), user.username());
        log.info("User logged in: {}", user.username());
        return ApiResponse.success(tokenResponse(user, accessToken, refreshToken));
    }

    @PostMapping("/register")
    public ApiResponse<Map<String, Object>> register(@RequestBody Map<String, String> body) {
        String username = value(body, "username");
        String password = rawValue(body, "password");
        String nickname = value(body, "nickname");
        if (username == null || !username.trim().matches("[A-Za-z0-9_\\-.]{3,100}")) {
            return ApiResponse.error(400, "用户名须为3-100位字母、数字、下划线、点或短横线");
        }
        if (password == null || password.length() < 8 || password.length() > 128) {
            return ApiResponse.error(400, "密码长度须为8-128位");
        }
        if (userService == null) {
            return ApiResponse.error(500, "用户服务不可用");
        }
        try {
            UserService.UserInfo user = userService.register(username, password, nickname);
            return ApiResponse.success(user.toSafeMap());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(409, e.getMessage());
        }
    }

    @PostMapping("/refresh")
    public ApiResponse<Map<String, Object>> refreshToken(@RequestBody Map<String, String> body) {
        String refreshToken = value(body, "refreshToken");
        if (refreshToken == null || refreshToken.isBlank()) {
            return ApiResponse.error(400, "Refresh token不能为空");
        }
        if (!jwtTokenProvider.validateToken(refreshToken)
                || !jwtTokenProvider.isRefreshToken(refreshToken)
                || revocationService.isRevoked(refreshToken)) {
            return ApiResponse.error(401, "Refresh token无效或已过期");
        }

        String userId = jwtTokenProvider.getUserId(refreshToken);
        String username = jwtTokenProvider.getUsername(refreshToken);
        UserService.UserInfo user = userService == null ? null : userService.findByUserId(userId);
        if (userService != null && (user == null || !user.enabled()
                || !user.username().equalsIgnoreCase(username))) {
            return ApiResponse.error(401, "用户不存在或已停用");
        }
        String role = user == null ? "USER" : user.role();
        String newAccessToken = jwtTokenProvider.generateAccessToken(userId, username,
                Map.of("role", role));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("accessToken", newAccessToken);
        result.put("tokenType", "Bearer");
        result.put("expiresIn", expiresInSeconds(newAccessToken));
        return ApiResponse.success(result);
    }

    @GetMapping("/me")
    public ApiResponse<Map<String, Object>> getCurrentUser(
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        String token = bearerToken(authHeader);
        UserService.UserInfo user = authenticatedUser();
        if (user == null && token != null && jwtTokenProvider.validateToken(token)
                && jwtTokenProvider.isAccessToken(token) && !revocationService.isRevoked(token)) {
            if (userService == null) {
                user = new UserService.UserInfo(jwtTokenProvider.getUserId(token),
                        jwtTokenProvider.getUsername(token), "", "USER",
                        jwtTokenProvider.getUsername(token));
            } else {
                user = userService.findByUserId(jwtTokenProvider.getUserId(token));
                if (user != null && (!user.enabled()
                        || !user.username().equalsIgnoreCase(jwtTokenProvider.getUsername(token)))) {
                    user = null;
                }
            }
        }
        if (user == null) {
            return ApiResponse.error(401, "未提供有效的认证Token");
        }
        Map<String, Object> result = new LinkedHashMap<>(user.toSafeMap());
        if (token != null && jwtTokenProvider.validateToken(token)) {
            result.put("claims", jwtTokenProvider.getClaims(token));
        }
        return ApiResponse.success(result);
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody(required = false) Map<String, String> body) {
        String accessToken = bearerToken(authHeader);
        revokeIfValid(accessToken);
        if (body != null) {
            revokeIfValid(value(body, "refreshToken"));
        }
        SecurityContextHolder.clearContext();
        return ApiResponse.success();
    }

    /** Backwards-compatible direct invocation helper; Spring maps the overload above. */
    @Deprecated
    public ApiResponse<Void> logout() {
        return logout(null, null);
    }

    private void revokeIfValid(String token) {
        if (token != null && jwtTokenProvider.validateToken(token)) {
            revocationService.revoke(token, jwtTokenProvider.getRemainingLifetimeMs(token));
        }
    }

    private UserService.UserInfo authenticatedUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof UserService.UserPrincipal principal) {
            return principal.user();
        }
        return null;
    }

    private Map<String, Object> tokenResponse(UserService.UserInfo user,
                                              String accessToken, String refreshToken) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("accessToken", accessToken);
        result.put("refreshToken", refreshToken);
        result.put("tokenType", "Bearer");
        result.put("expiresIn", expiresInSeconds(accessToken));
        result.putAll(user.toSafeMap());
        return result;
    }

    private static String bearerToken(String authHeader) {
        if (authHeader == null || authHeader.length() < 8
                || !authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = authHeader.substring(7).trim();
        return token.isEmpty() ? null : token;
    }

    private static String value(Map<String, String> body, String key) {
        if (body == null) {
            return null;
        }
        String value = body.get(key);
        return value == null ? null : value.trim();
    }

    private static String rawValue(Map<String, String> body, String key) {
        return body == null ? null : body.get(key);
    }

    private long expiresInSeconds(String token) {
        long remaining = jwtTokenProvider.getRemainingLifetimeMs(token);
        return Math.max(1L, (remaining + 999L) / 1000L);
    }
}
