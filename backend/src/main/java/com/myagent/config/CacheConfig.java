package com.myagent.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared Redis cache policy.
 *
 * <p>Only derived, bounded-lived data is cached.  The cache names are kept
 * explicit so a new cache cannot accidentally inherit an overly long TTL.</p>
 */
@Configuration
@EnableCaching
public class CacheConfig {

    public static final String EMBEDDING_QUERY = "embeddingQuery";
    public static final String EMBEDDING_CHUNK = "embeddingChunk";
    public static final String RAG_SEARCH = "ragSearch";
    public static final String AUTH_TOKEN_REVOCATIONS = "auth-token-revocations";

    @Bean
    public RedisCacheManager cacheManager(RedisConnectionFactory connectionFactory,
                                          ObjectMapper objectMapper,
                                          @Value("${myagent.auth.jwt.refresh-token-expiration:604800000}")
                                          long refreshTokenExpirationMs) {
        StringRedisSerializer keySerializer = new StringRedisSerializer();
        // JSON avoids Java native serialization. Cache readers accept both
        // concrete arrays/records and generic collection forms after decoding.
        GenericJackson2JsonRedisSerializer valueSerializer =
                new GenericJackson2JsonRedisSerializer(objectMapper.copy());

        RedisCacheConfiguration defaults = cacheConfiguration(Duration.ofMinutes(1),
                keySerializer, valueSerializer);
        Map<String, RedisCacheConfiguration> perCache = new LinkedHashMap<>();
        perCache.put(EMBEDDING_QUERY, cacheConfiguration(Duration.ofMinutes(30),
                keySerializer, valueSerializer));
        // Chunk embeddings are immutable for a given model/content hash and
        // are expensive to regenerate, so retain them for thirty days.
        perCache.put(EMBEDDING_CHUNK, cacheConfiguration(Duration.ofDays(30),
                keySerializer, valueSerializer));
        perCache.put(RAG_SEARCH, cacheConfiguration(Duration.ofMinutes(1),
                keySerializer, valueSerializer));
        // Keep revocations longer than the configured refresh-token lifetime
        // so a logout remains effective at the expiry boundary.
        long minimumRevocationTtl = Duration.ofDays(8).toMillis();
        long configuredRefreshTtl = Math.max(1L, refreshTokenExpirationMs);
        long safetyWindow = Duration.ofHours(1).toMillis();
        long refreshWithSafetyWindow = configuredRefreshTtl > Long.MAX_VALUE - safetyWindow
                ? Long.MAX_VALUE : configuredRefreshTtl + safetyWindow;
        long revocationTtl = Math.max(minimumRevocationTtl, refreshWithSafetyWindow);
        perCache.put(AUTH_TOKEN_REVOCATIONS, cacheConfiguration(Duration.ofMillis(revocationTtl),
                keySerializer, valueSerializer));

        return RedisCacheManager.builder(connectionFactory)
                .cacheDefaults(defaults)
                .withInitialCacheConfigurations(perCache)
                .build();
    }

    private RedisCacheConfiguration cacheConfiguration(Duration ttl,
                                                        StringRedisSerializer keySerializer,
                                                        GenericJackson2JsonRedisSerializer valueSerializer) {
        return RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(ttl)
                .disableCachingNullValues()
                .computePrefixWith(cacheName -> "myagent:cache:" + cacheName + "::")
                .serializeKeysWith(RedisSerializationContext.SerializationPair
                        .fromSerializer(keySerializer))
                .serializeValuesWith(RedisSerializationContext.SerializationPair
                        .fromSerializer(valueSerializer));
    }
}
