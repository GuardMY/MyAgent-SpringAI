package com.myagent.plugin.auth;

import jakarta.servlet.DispatcherType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class JwtAuthenticationFilterTest {

    private JwtTokenProvider tokenProvider;
    private JwtAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        tokenProvider = new JwtTokenProvider();
        ReflectionTestUtils.setField(tokenProvider, "jwtSecret",
                "jwt-authentication-filter-test-secret-at-least-32-bytes");
        UserService userService = new UserService(new BCryptPasswordEncoder());
        filter = new JwtAuthenticationFilter(tokenProvider, userService, new TokenRevocationService());
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void authenticatesAsyncDispatchFromTheBearerHeader() throws Exception {
        String token = tokenProvider.generateAccessToken("user_admin", "admin", Map.of());
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setDispatcherType(DispatcherType.ASYNC);
        request.addHeader("Authorization", "Bearer " + token);
        AtomicReference<Authentication> authentication = new AtomicReference<>();

        filter.doFilter(request, new MockHttpServletResponse(), (req, res) ->
                authentication.set(SecurityContextHolder.getContext().getAuthentication()));

        assertThat(authentication.get()).isNotNull();
        assertThat(authentication.get().getPrincipal()).isInstanceOf(UserService.UserPrincipal.class);
        UserService.UserPrincipal principal =
                (UserService.UserPrincipal) authentication.get().getPrincipal();
        assertThat(principal.userId()).isEqualTo("user_admin");
    }
}
