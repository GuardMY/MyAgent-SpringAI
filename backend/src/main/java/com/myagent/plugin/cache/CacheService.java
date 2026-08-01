package com.myagent.plugin.cache;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 全局缓存服务 — 预留扩展
 *
 * 提供统一的缓存操作接口，支持：
 * - 字符串缓存
 * - 对象缓存 (JSON序列化)
 * - Hash缓存
 * - 列表缓存
 * - TTL过期策略
 * - 缓存统计 (命中率)
 * - 缓存预热
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CacheService {

    private final RedisTemplate<String, Object> redisTemplate;

    /** 缓存统计 */
    private final Map<String, CacheStats> statsMap = new ConcurrentHashMap<>();

    /** 默认缓存域 */
    private static final String DEFAULT_REGION = "default";

    // ==================== 基础操作 ====================

    /**
     * 设置缓存 (带TTL)
     * @param region 缓存域 (用于分组管理和统计)
     * @param key    缓存键
     * @param value  缓存值
     * @param ttl    过期时间
     */
    public void set(String region, String key, Object value, Duration ttl) {
        String fullKey = buildKey(region, key);
        redisTemplate.opsForValue().set(fullKey, value, ttl);
        recordWrite(region);
    }

    /**
     * 设置缓存 (使用默认域)
     */
    public void set(String key, Object value, Duration ttl) {
        set(DEFAULT_REGION, key, value, ttl);
    }

    /**
     * 获取缓存
     * @return 缓存值，不存在返回null
     */
    @SuppressWarnings("unchecked")
    public <T> T get(String region, String key) {
        String fullKey = buildKey(region, key);
        Object value = redisTemplate.opsForValue().get(fullKey);
        if (value != null) {
            recordHit(region);
            return (T) value;
        }
        recordMiss(region);
        return null;
    }

    /**
     * 获取缓存 (使用默认域)
     */
    public <T> T get(String key) {
        return get(DEFAULT_REGION, key);
    }

    /**
     * 获取或加载 (Cache-Aside模式)
     */
    @SuppressWarnings("unchecked")
    public <T> T getOrLoad(String region, String key, Duration ttl,
                            java.util.function.Supplier<T> loader) {
        T value = (T) get(region, key);
        if (value != null) {
            return value;
        }

        // 加载数据
        value = loader.get();
        if (value != null) {
            set(region, key, value, ttl);
        }
        return value;
    }

    /**
     * 删除缓存
     */
    public void delete(String region, String key) {
        String fullKey = buildKey(region, key);
        redisTemplate.delete(fullKey);
    }

    /**
     * 删除整个域的缓存
     */
    public void deleteRegion(String region) {
        String pattern = buildKey(region, "*");
        Set<String> keys = redisTemplate.keys(pattern);
        if (keys != null && !keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
        log.info("Cache region deleted: {}", region);
    }

    /**
     * 检查缓存是否存在
     */
    public boolean exists(String region, String key) {
        String fullKey = buildKey(region, key);
        Boolean exists = redisTemplate.hasKey(fullKey);
        return Boolean.TRUE.equals(exists);
    }

    /**
     * 设置过期时间
     */
    public void expire(String region, String key, Duration ttl) {
        String fullKey = buildKey(region, key);
        redisTemplate.expire(fullKey, ttl);
    }

    // ==================== Hash操作 ====================

    /**
     * 设置Hash字段
     */
    public void hset(String region, String hashKey, String field, Object value) {
        String fullKey = buildKey(region, hashKey);
        redisTemplate.opsForHash().put(fullKey, field, value);
        recordWrite(region);
    }

    /**
     * 获取Hash字段
     */
    @SuppressWarnings("unchecked")
    public <T> T hget(String region, String hashKey, String field) {
        String fullKey = buildKey(region, hashKey);
        Object value = redisTemplate.opsForHash().get(fullKey, field);
        if (value != null) {
            recordHit(region);
            return (T) value;
        }
        recordMiss(region);
        return null;
    }

    /**
     * 获取Hash所有字段
     */
    public Map<Object, Object> hgetAll(String region, String hashKey) {
        String fullKey = buildKey(region, hashKey);
        Map<Object, Object> entries = redisTemplate.opsForHash().entries(fullKey);
        recordHit(region);
        return entries;
    }

    /**
     * 删除Hash字段
     */
    public void hdel(String region, String hashKey, String... fields) {
        String fullKey = buildKey(region, hashKey);
        redisTemplate.opsForHash().delete(fullKey, (Object[]) fields);
    }

    // ==================== 列表操作 (用于消息队列) ====================

    /**
     * 左推入列表
     */
    public void lpush(String region, String listKey, Object value) {
        String fullKey = buildKey(region, listKey);
        redisTemplate.opsForList().leftPush(fullKey, value);
    }

    /**
     * 右弹出列表 (阻塞)
     */
    @SuppressWarnings("unchecked")
    public <T> T brpop(String region, String listKey, long timeoutSeconds) {
        String fullKey = buildKey(region, listKey);
        Object value = redisTemplate.opsForList()
                .rightPop(fullKey, timeoutSeconds, TimeUnit.SECONDS);
        return value != null ? (T) value : null;
    }

    // ==================== 统计 ====================

    /**
     * 获取缓存统计
     */
    public Map<String, Object> getStats(String region) {
        CacheStats stats = statsMap.getOrDefault(region, new CacheStats());
        long total = stats.hits.get() + stats.misses.get();
        return Map.of(
                "region", region,
                "hits", stats.hits.get(),
                "misses", stats.misses.get(),
                "writes", stats.writes.get(),
                "hit_rate", total > 0 ? String.format("%.2f%%",
                        100.0 * stats.hits.get() / total) : "N/A"
        );
    }

    /**
     * 获取所有区域统计
     */
    public Map<String, Object> getAllStats() {
        Map<String, Object> result = new LinkedHashMap<>();
        for (String region : statsMap.keySet()) {
            result.put(region, getStats(region));
        }
        return result;
    }

    /**
     * 缓存预热 (预留)
     * 应用启动时批量加载热点数据到缓存
     */
    public void warmup(String region, Map<String, Object> data, Duration ttl) {
        log.info("Cache warmup started: region={}, entries={}", region, data.size());
        data.forEach((key, value) -> set(region, key, value, ttl));
        log.info("Cache warmup completed: region={}", region);
    }

    /**
     * 清空所有缓存 (危险操作)
     */
    public void clearAll() {
        Set<String> keys = redisTemplate.keys("myagent:cache:*");
        if (keys != null && !keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
        statsMap.clear();
        log.warn("All caches cleared!");
    }

    // ==================== 内部 ====================

    private String buildKey(String region, String key) {
        return "myagent:cache:" + region + ":" + key;
    }

    private void recordHit(String region) {
        statsMap.computeIfAbsent(region, k -> new CacheStats()).hits.incrementAndGet();
    }

    private void recordMiss(String region) {
        statsMap.computeIfAbsent(region, k -> new CacheStats()).misses.incrementAndGet();
    }

    private void recordWrite(String region) {
        statsMap.computeIfAbsent(region, k -> new CacheStats()).writes.incrementAndGet();
    }

    private static class CacheStats {
        final AtomicLong hits = new AtomicLong(0);
        final AtomicLong misses = new AtomicLong(0);
        final AtomicLong writes = new AtomicLong(0);
    }
}
