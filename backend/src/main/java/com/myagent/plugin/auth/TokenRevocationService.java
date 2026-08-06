package com.myagent.plugin.auth;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stores revoked JWT fingerprints until their natural expiry.
 *
 * <p>The primary store is the Spring Cache named
 * {@code auth-token-revocations}.  With a Redis CacheManager this is shared by
 * all application instances.  A bounded local map is retained as a fallback
 * for development and unit tests where Redis is not configured.</p>
 */
@Service
public class TokenRevocationService {

    private final Cache distributedCache;
    private final Map<String, Long> localRevocations = new ConcurrentHashMap<>();

    public TokenRevocationService(ObjectProvider<CacheManager> cacheManagerProvider) {
        CacheManager cacheManager = cacheManagerProvider.getIfAvailable();
        this.distributedCache = cacheManager == null
                ? null : cacheManager.getCache("auth-token-revocations");
    }

    /** Test-friendly fallback constructor. */
    @Deprecated
    public TokenRevocationService() {
        this.distributedCache = null;
    }

    public void revoke(String token, long remainingLifetimeMs) {
        if (token == null || token.isBlank() || remainingLifetimeMs <= 0) {
            return;
        }
        String key = fingerprint(token);
        long expiresAt = System.currentTimeMillis() + remainingLifetimeMs;
        localRevocations.put(key, expiresAt);
        if (distributedCache != null) {
            // Store the absolute expiry as the value.  This remains correct if
            // the configured cache TTL is longer than the JWT lifetime.
            try {
                distributedCache.put(key, expiresAt);
            } catch (RuntimeException ignored) {
                // Redis is an optimization for revocation propagation.  A
                // temporary outage must not make login/logout endpoints fail.
            }
        }
        trimLocalEntries();
    }

    public boolean isRevoked(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        String key = fingerprint(token);
        long now = System.currentTimeMillis();

        Long localExpiry = localRevocations.get(key);
        if (localExpiry != null) {
            if (localExpiry > now) {
                return true;
            }
            localRevocations.remove(key, localExpiry);
        }

        if (distributedCache != null) {
            try {
                Object value = distributedCache.get(key, Object.class);
                Long expiry = asLong(value);
                if (expiry != null && expiry > now) {
                    // Warm the local fast path while retaining the distributed copy.
                    localRevocations.put(key, expiry);
                    return true;
                }
                if (expiry != null && expiry <= now) {
                    distributedCache.evict(key);
                }
            } catch (RuntimeException ignored) {
                // Fall back to the local revocation map while Redis recovers.
            }
        }
        return false;
    }

    /** Visible for focused tests without exposing raw token material. */
    String keyFor(String token) {
        return fingerprint(token);
    }

    private void trimLocalEntries() {
        if (localRevocations.size() <= 10_000) {
            return;
        }
        long now = System.currentTimeMillis();
        localRevocations.entrySet().removeIf(entry -> entry.getValue() <= now);
        // A malformed client should not be able to grow this fallback without
        // bound if Redis is unavailable.
        if (localRevocations.size() > 12_000) {
            localRevocations.keySet().stream().limit(2_000)
                    .forEach(localRevocations::remove);
        }
    }

    private static Long asLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text) {
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String fingerprint(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                result.append(String.format("%02x", value));
            }
            return result.toString();
        } catch (Exception e) {
            return Integer.toHexString(token.hashCode());
        }
    }
}
