package com.myagent.plugin.auth;

import com.myagent.dao.entity.User;
import com.myagent.dao.mapper.UserMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * User lookup and password management service.
 *
 * <p>Production instances use {@link UserMapper}; the password-only
 * constructor is intentionally retained for lightweight controller tests that
 * construct this service without a Spring/MyBatis context.</p>
 */
@Slf4j
@Service
public class UserService implements UserDetailsService {

    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;

    /** Test-only fallback; never used by a normal Spring application context. */
    private final Map<String, UserInfo> fallbackUsers = new ConcurrentHashMap<>();

    @Autowired
    public UserService(UserMapper userMapper, PasswordEncoder passwordEncoder) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
    }

    /**
     * Backwards-compatible constructor for existing direct-controller tests.
     */
    @Deprecated
    public UserService(PasswordEncoder passwordEncoder) {
        this.userMapper = null;
        this.passwordEncoder = passwordEncoder;
        fallbackUsers.put("admin", new UserInfo(
                "user_admin", "admin", passwordEncoder.encode("admin123"),
                "ADMIN", "系统管理员", true));
    }

    /** Register a user after the controller has performed shape validation. */
    @Transactional
    public UserInfo register(String username, String rawPassword, String nickname) {
        String normalized = normalizeUsername(username);
        if (normalized == null || rawPassword == null || rawPassword.isBlank()) {
            throw new IllegalArgumentException("用户名和密码不能为空");
        }

        if (userMapper == null) {
            if (fallbackUsers.containsKey(normalized)) {
                throw new IllegalArgumentException("用户名已存在");
            }
            UserInfo created = new UserInfo(
                    newUserId(), normalized, passwordEncoder.encode(rawPassword),
                    "USER", defaultNickname(nickname, normalized), true);
            fallbackUsers.put(normalized, created);
            log.info("User registered: {}", normalized);
            return created;
        }

        if (userMapper.findByUsername(normalized) != null) {
            throw new IllegalArgumentException("用户名已存在");
        }

        User entity = new User();
        entity.setUserId(newUserId());
        entity.setUsername(normalized);
        entity.setPasswordHash(passwordEncoder.encode(rawPassword));
        entity.setNickname(defaultNickname(nickname, normalized));
        entity.setRole("USER");
        entity.setEnabled(true);
        entity.setDeleted(0);
        try {
            userMapper.insert(entity);
        } catch (DuplicateKeyException e) {
            // Keep the public error stable even when two registrations race.
            throw new IllegalArgumentException("用户名已存在", e);
        }
        log.info("User registered: {}", normalized);
        return toInfo(entity);
    }

    /** Look up an enabled or disabled user by login name. */
    public UserInfo findByUsername(String username) {
        String normalized = normalizeUsername(username);
        if (normalized == null) {
            return null;
        }
        if (userMapper == null) {
            return fallbackUsers.get(normalized);
        }
        User user = userMapper.findByUsername(normalized);
        return user == null ? null : toInfo(user);
    }

    /** Look up a user by the stable identifier embedded in JWT subjects. */
    public UserInfo findByUserId(String userId) {
        if (userId == null || userId.isBlank()) {
            return null;
        }
        if (userMapper == null) {
            return fallbackUsers.values().stream()
                    .filter(user -> user.userId().equals(userId))
                    .findFirst().orElse(null);
        }
        User user = userMapper.findByUserId(userId);
        return user == null ? null : toInfo(user);
    }

    public boolean verifyPassword(String rawPassword, String encodedPassword) {
        return rawPassword != null && encodedPassword != null
                && passwordEncoder.matches(rawPassword, encodedPassword);
    }

    /** Authenticate without exposing whether a username exists to callers. */
    public UserInfo authenticate(String username, String rawPassword) {
        UserInfo user = findByUsername(username);
        if (user == null || !user.enabled() || !verifyPassword(rawPassword, user.encodedPassword())) {
            return null;
        }
        return user;
    }

    /** Spring Security's standard DAO authentication integration. */
    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        UserInfo user = findByUsername(username);
        if (user == null) {
            throw new UsernameNotFoundException("用户不存在");
        }
        return new UserPrincipal(user);
    }

    private UserInfo toInfo(User user) {
        return new UserInfo(
                user.getUserId(), user.getUsername(), user.getPasswordHash(),
                normalizeRole(user.getRole()), defaultNickname(user.getNickname(), user.getUsername()),
                !Boolean.FALSE.equals(user.getEnabled()));
    }

    private static String normalizeUsername(String username) {
        if (username == null) {
            return null;
        }
        String value = username.trim();
        return value.isEmpty() ? null : value.toLowerCase(Locale.ROOT);
    }

    private static String normalizeRole(String role) {
        if (role == null || role.isBlank()) {
            return "USER";
        }
        String normalized = role.trim().toUpperCase(Locale.ROOT);
        return normalized.startsWith("ROLE_") ? normalized.substring(5) : normalized;
    }

    private static String defaultNickname(String nickname, String username) {
        return nickname == null || nickname.isBlank() ? username : nickname.trim();
    }

    private static String newUserId() {
        return "user_" + UUID.randomUUID().toString().replace("-", "");
    }

    /** Safe user representation used by auth responses and JWT principals. */
    public record UserInfo(String userId, String username, String encodedPassword,
                           String role, String nickname, boolean enabled) {

        /** Compatibility constructor used by older callers. */
        public UserInfo(String userId, String username, String encodedPassword,
                        String role, String nickname) {
            this(userId, username, encodedPassword, role, nickname, true);
        }

        public Map<String, Object> toSafeMap() {
            Map<String, Object> safe = new LinkedHashMap<>();
            safe.put("userId", userId);
            safe.put("username", username);
            safe.put("role", role);
            safe.put("nickname", nickname);
            safe.put("enabled", enabled);
            return Collections.unmodifiableMap(safe);
        }
    }

    /** UserDetails carrying the stable domain user ID for downstream services. */
    public static final class UserPrincipal implements UserDetails {
        private final UserInfo user;

        public UserPrincipal(UserInfo user) {
            this.user = user;
        }

        public UserInfo user() {
            return user;
        }

        public String userId() {
            return user.userId();
        }

        @Override
        public java.util.Collection<org.springframework.security.core.GrantedAuthority> getAuthorities() {
            return Collections.singletonList(new SimpleGrantedAuthority("ROLE_" + normalizeRole(user.role())));
        }

        @Override
        public String getPassword() {
            return user.encodedPassword();
        }

        @Override
        public String getUsername() {
            return user.username();
        }

        @Override
        public boolean isAccountNonExpired() {
            return true;
        }

        @Override
        public boolean isAccountNonLocked() {
            return true;
        }

        @Override
        public boolean isCredentialsNonExpired() {
            return true;
        }

        @Override
        public boolean isEnabled() {
            return user.enabled();
        }
    }
}
