package com.myagent.plugin.auth;

import com.myagent.dao.dto.ApiResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AuthControllerTest {

    private JwtTokenProvider tokenProvider;
    private AuthController controller;

    @BeforeEach
    void setUp() {
        tokenProvider = new JwtTokenProvider();
        ReflectionTestUtils.setField(tokenProvider, "jwtSecret",
                "auth-controller-test-secret-with-at-least-thirty-two-bytes");
        ReflectionTestUtils.setField(tokenProvider, "accessTokenExpiration", 60_000L);
        ReflectionTestUtils.setField(tokenProvider, "refreshTokenExpiration", 60_000L);
        controller = new AuthController(tokenProvider, new UserService(new BCryptPasswordEncoder()));
    }

    @Test
    void registersLogsInRefreshesAndRevokesTokens() {
        ApiResponse<Map<String, Object>> registration = controller.register(Map.of(
                "username", "alice", "password", "password-123", "nickname", "Alice"));
        assertThat(registration.getCode()).isEqualTo(200);
        assertThat(registration.getData()).doesNotContainKey("encodedPassword");

        ApiResponse<Map<String, Object>> login = controller.login(Map.of(
                "username", "alice", "password", "password-123"));
        assertThat(login.getCode()).isEqualTo(200);
        String accessToken = (String) login.getData().get("accessToken");
        String refreshToken = (String) login.getData().get("refreshToken");
        assertThat(tokenProvider.validateToken(accessToken)).isTrue();
        assertThat(tokenProvider.isAccessToken(accessToken)).isTrue();
        assertThat(tokenProvider.isRefreshToken(refreshToken)).isTrue();

        ApiResponse<Map<String, Object>> me = controller.getCurrentUser("Bearer " + accessToken);
        assertThat(me.getCode()).isEqualTo(200);
        assertThat(me.getData()).containsEntry("username", "alice")
                .containsEntry("role", "USER");

        ApiResponse<Map<String, Object>> refresh = controller.refreshToken(Map.of(
                "refreshToken", refreshToken));
        assertThat(refresh.getCode()).isEqualTo(200);
        assertThat(tokenProvider.isAccessToken((String) refresh.getData().get("accessToken"))).isTrue();

        controller.logout("Bearer " + accessToken, Map.of("refreshToken", refreshToken));
        assertThat(controller.refreshToken(Map.of("refreshToken", refreshToken)).getCode()).isEqualTo(401);
    }

    @Test
    void rejectsAccessTokenAtRefreshEndpoint() {
        String accessToken = tokenProvider.generateAccessToken("user_1", "alice", Map.of("role", "USER"));
        assertThat(controller.refreshToken(Map.of("refreshToken", accessToken)).getCode()).isEqualTo(401);
    }
}
