package com.myagent.plugin.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** Reads Bearer access tokens and establishes the Spring Security context. */
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtTokenProvider tokenProvider;
    private final UserService userService;
    private final TokenRevocationService revocationService;

    @Autowired
    public JwtAuthenticationFilter(JwtTokenProvider tokenProvider,
                                   UserService userService,
                                   TokenRevocationService revocationService) {
        this.tokenProvider = tokenProvider;
        this.userService = userService;
        this.revocationService = revocationService;
    }

    /** Compatibility constructor for focused filter tests. */
    @Deprecated
    public JwtAuthenticationFilter(JwtTokenProvider tokenProvider, UserService userService) {
        this(tokenProvider, userService, new TokenRevocationService());
    }

    /**
     * StreamingResponseBody completes through a servlet ASYNC redispatch. The
     * SecurityContext is request-scoped for this stateless JWT application, so
     * authenticate that dispatch from the original Bearer header as well.
     */
    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String token = resolveBearerToken(request);
        if (token != null && SecurityContextHolder.getContext().getAuthentication() == null
                && tokenProvider.validateToken(token)) {
            try {
                if (tokenProvider.isAccessToken(token)
                        && !revocationService.isRevoked(token)) {
                    String userId = tokenProvider.getUserId(token);
                    UserService.UserInfo user = userService.findByUserId(userId);
                    // Reload the user so disabled/deleted accounts stop working
                    // before their JWT naturally expires.
                    String tokenUsername = tokenProvider.getUsername(token);
                    if (user != null && user.enabled()
                            && tokenUsername != null && tokenUsername.equals(user.username())) {
                        UserService.UserPrincipal principal = new UserService.UserPrincipal(user);
                        UsernamePasswordAuthenticationToken authentication =
                                new UsernamePasswordAuthenticationToken(
                                        principal, null, principal.getAuthorities());
                        authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                        SecurityContext context = SecurityContextHolder.createEmptyContext();
                        context.setAuthentication(authentication);
                        SecurityContextHolder.setContext(context);
                    }
                }
            } catch (RuntimeException ignored) {
                // Invalid claims or a transient user lookup must not turn a
                // missing/invalid bearer token into a 500 response.
                SecurityContextHolder.clearContext();
            }
        }
        filterChain.doFilter(request, response);
    }

    private static String resolveBearerToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || header.length() < 8
                || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = header.substring(7).trim();
        return token.isEmpty() ? null : token;
    }
}
