package com.myagent.plugin.auth;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/** Small bridge from application services/controllers to the JWT principal. */
public final class AuthenticationContext {

    private AuthenticationContext() {
    }

    /**
     * Return the JWT principal's stable user id when present.  The fallback is
     * retained for direct unit tests and non-web maintenance jobs.
     */
    public static String currentUserIdOr(String fallback) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof UserService.UserPrincipal principal) {
            return principal.userId();
        }
        return fallback == null || fallback.isBlank() ? "default" : fallback;
    }
}
