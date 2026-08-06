package com.myagent.plugin.auth;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Creates and validates signed, stateless access and refresh JWTs. */
@Slf4j
@Component
public class JwtTokenProvider {

    @Value("${myagent.auth.jwt.secret:myagent-springai-default-jwt-secret-key-2025}")
    private String jwtSecret = "myagent-springai-default-jwt-secret-key-2025";

    @Value("${myagent.auth.jwt.access-token-expiration:3600000}")
    private long accessTokenExpiration = 3_600_000L;

    @Value("${myagent.auth.jwt.refresh-token-expiration:604800000}")
    private long refreshTokenExpiration = 604_800_000L;

    public String generateAccessToken(String userId, String username, Map<String, Object> claims) {
        Map<String, Object> safeClaims = claims == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(claims);
        // The token kind is controlled by this provider, never by a caller's
        // arbitrary claims map.
        safeClaims.put("type", "access");
        return buildToken(userId, username, safeClaims, accessTokenExpiration);
    }

    public String generateRefreshToken(String userId, String username) {
        return buildToken(userId, username, Map.of("type", "refresh"), refreshTokenExpiration);
    }

    public boolean validateToken(String token) {
        try {
            if (token == null || token.isBlank()) {
                return false;
            }
            parseToken(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            log.debug("JWT validation failed: {}", e.getMessage());
            return false;
        }
    }

    public String getUserId(String token) {
        return parseToken(token).getSubject();
    }

    public String getUsername(String token) {
        Object username = parseToken(token).get("username");
        return username == null ? null : username.toString();
    }

    public String getTokenType(String token) {
        Object type = parseToken(token).get("type");
        return type == null ? "access" : type.toString();
    }

    public boolean isRefreshToken(String token) {
        return "refresh".equalsIgnoreCase(getTokenType(token));
    }

    public boolean isAccessToken(String token) {
        return "access".equalsIgnoreCase(getTokenType(token));
    }

    public String getTokenId(String token) {
        String id = parseToken(token).getId();
        return id == null ? tokenFingerprint(token) : id;
    }

    public Date getExpiration(String token) {
        return parseToken(token).getExpiration();
    }

    public long getRemainingLifetimeMs(String token) {
        Date expiration = getExpiration(token);
        return Math.max(0L, expiration.getTime() - System.currentTimeMillis());
    }

    /** Claims are returned only after signature and expiration validation. */
    public Map<String, Object> getClaims(String token) {
        return parseToken(token);
    }

    public boolean isExpiringSoon(String token, long withinMs) {
        return getExpiration(token).getTime() - System.currentTimeMillis() < withinMs;
    }

    private String buildToken(String userId, String username,
                              Map<String, Object> extraClaims, long expiration) {
        if (userId == null || userId.isBlank() || username == null || username.isBlank()) {
            throw new IllegalArgumentException("JWT subject and username are required");
        }
        long effectiveExpiration = Math.max(1L, expiration);
        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + effectiveExpiration);

        var builder = Jwts.builder()
                .subject(userId)
                .id(UUID.randomUUID().toString())
                .claim("username", username)
                .issuedAt(now)
                .expiration(expiryDate);
        if (extraClaims != null) {
            extraClaims.forEach(builder::claim);
        }
        return builder.signWith(getSigningKey()).compact();
    }

    private Claims parseToken(String token) {
        return Jwts.parser()
                .verifyWith(getSigningKey())
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    private SecretKey getSigningKey() {
        byte[] keyBytes = (jwtSecret == null ? "" : jwtSecret).getBytes(StandardCharsets.UTF_8);
        // HS256 requires at least 256 bits.  Keep a development fallback usable,
        // while deployments should always provide a random 32+ byte secret.
        if (keyBytes.length < 32) {
            byte[] padded = new byte[32];
            System.arraycopy(keyBytes, 0, padded, 0, Math.min(keyBytes.length, padded.length));
            keyBytes = padded;
        }
        return Keys.hmacShaKeyFor(keyBytes);
    }

    private static String tokenFingerprint(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                result.append(String.format("%02x", value));
            }
            return result.toString();
        } catch (Exception e) {
            // SHA-256 is required by every Java runtime; this is defensive only.
            return Integer.toHexString(token.hashCode());
        }
    }
}
