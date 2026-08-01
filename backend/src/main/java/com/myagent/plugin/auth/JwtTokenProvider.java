package com.myagent.plugin.auth;

import io.jsonwebtoken.*;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Map;

/**
 * JWT Token提供者 — 预留扩展
 *
 * 功能：
 * - Token生成 (Access Token + Refresh Token)
 * - Token验证
 * - Token解析 (提取用户信息)
 * - Token过期检查
 */
@Slf4j
@Component
public class JwtTokenProvider {

    @Value("${myagent.auth.jwt.secret:myagent-springai-default-jwt-secret-key-2025}")
    private String jwtSecret;

    @Value("${myagent.auth.jwt.access-token-expiration:3600000}")
    private long accessTokenExpiration; // 默认1小时

    @Value("${myagent.auth.jwt.refresh-token-expiration:604800000}")
    private long refreshTokenExpiration; // 默认7天

    /**
     * 生成Access Token
     */
    public String generateAccessToken(String userId, String username, Map<String, Object> claims) {
        return buildToken(userId, username, claims, accessTokenExpiration);
    }

    /**
     * 生成Refresh Token
     */
    public String generateRefreshToken(String userId, String username) {
        return buildToken(userId, username, Map.of("type", "refresh"), refreshTokenExpiration);
    }

    /**
     * 验证Token是否有效
     */
    public boolean validateToken(String token) {
        try {
            parseToken(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            log.debug("JWT validation failed: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 从Token中提取用户ID
     */
    public String getUserId(String token) {
        return parseToken(token).getSubject();
    }

    /**
     * 从Token中提取用户名
     */
    public String getUsername(String token) {
        return (String) parseToken(token).get("username");
    }

    /**
     * 从Token中提取自定义Claims
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getClaims(String token) {
        return parseToken(token);
    }

    /**
     * 检查Token是否即将过期
     * @param token Token
     * @param withinMs 在指定毫秒内过期返回true
     */
    public boolean isExpiringSoon(String token, long withinMs) {
        Date expiration = parseToken(token).getExpiration();
        return expiration.getTime() - System.currentTimeMillis() < withinMs;
    }

    private String buildToken(String userId, String username, Map<String, Object> extraClaims, long expiration) {
        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + expiration);

        JwtBuilder builder = Jwts.builder()
                .subject(userId)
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
        byte[] keyBytes = jwtSecret.getBytes(StandardCharsets.UTF_8);
        // 确保密钥长度 >= 256 bits (32 bytes) for HS256
        if (keyBytes.length < 32) {
            byte[] padded = new byte[32];
            System.arraycopy(keyBytes, 0, padded, 0, Math.min(keyBytes.length, 32));
            keyBytes = padded;
        }
        return Keys.hmacShaKeyFor(keyBytes);
    }
}
