package com.myagent.core.memory.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.myagent.common.util.TokenUtil;
import com.myagent.config.MemoryConfig;
import com.myagent.core.memory.BaseMemory;
import com.myagent.core.memory.MemoryEntry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 短期记忆 — Redis缓存存储
 * 存储用户近期会话完整上下文，默认7天过期
 */
@Slf4j
@Component
public class ShortTermMemory implements BaseMemory {

    private static final String REDIS_KEY_PREFIX = "myagent:memory:short:";
    private static final String FIELD_PREFIX = "entry:";

    private final RedisTemplate<String, Object> redisTemplate;
    private final MemoryConfig memoryConfig;
    private final ObjectMapper objectMapper;

    public ShortTermMemory(RedisTemplate<String, Object> redisTemplate,
                           MemoryConfig memoryConfig) {
        this.redisTemplate = redisTemplate;
        this.memoryConfig = memoryConfig;
        // MemoryEntry 含 LocalDateTime 字段，必须注册 JavaTimeModule 否则序列化失败导致记忆丢失
        this.objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    @Override
    public void save(String sessionId, String role, String content) {
        String key = buildKey(sessionId);
        String field = FIELD_PREFIX + UUID.randomUUID().toString().substring(0, 8);

        MemoryEntry entry = MemoryEntry.builder()
                .id(field)
                .sessionId(sessionId)
                .role(role)
                .content(content)
                .level("short_term")
                .weight(0.8)
                .createTime(LocalDateTime.now())
                .lastAccessTime(LocalDateTime.now())
                .accessCount(1)
                .estimatedTokens(TokenUtil.estimateTokens(content))
                .build();

        try {
            String json = objectMapper.writeValueAsString(entry);
            redisTemplate.opsForHash().put(key, field, json);

            // 设置过期时间
            int ttlDays = memoryConfig.getShortTerm().getTtlDays();
            redisTemplate.expire(key, Duration.ofDays(ttlDays));

            // 检查容量限制
            Long size = redisTemplate.opsForHash().size(key);
            int maxEntries = memoryConfig.getShortTerm().getMaxEntries();
            if (size != null && size > maxEntries) {
                // 删除最旧的条目 (简单实现：删除前10%)
                long toRemove = maxEntries / 10;
                Set<Object> allFields = redisTemplate.opsForHash().keys(key);
                if (allFields != null && toRemove > 0) {
                    allFields.stream()
                            .limit(toRemove)
                            .forEach(f -> redisTemplate.opsForHash().delete(key, f));
                }
            }

            log.debug("Short-term memory saved: session={}, entry={}, tokens={}",
                    sessionId, field, entry.getEstimatedTokens());
        } catch (JsonProcessingException e) {
            log.error("Failed to serialize memory entry", e);
        }
    }

    @Override
    public void saveAll(String sessionId, List<Map<String, String>> messages) {
        for (Map<String, String> msg : messages) {
            save(sessionId, msg.get("role"), msg.get("content"));
        }
    }

    @Override
    public List<MemoryEntry> recall(String sessionId, int maxTokens) {
        String key = buildKey(sessionId);
        Map<Object, Object> rawEntries = redisTemplate.opsForHash().entries(key);

        if (rawEntries.isEmpty()) {
            return List.of();
        }

        List<MemoryEntry> entries = rawEntries.values().stream()
                .map(v -> {
                    try {
                        return objectMapper.readValue(v.toString(), MemoryEntry.class);
                    } catch (JsonProcessingException e) {
                        log.warn("Failed to deserialize memory entry", e);
                        return null;
                    }
                })
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(MemoryEntry::getCreateTime))
                .collect(Collectors.toList());

        // 按Token限制裁剪
        List<MemoryEntry> result = new ArrayList<>();
        int tokenSum = 0;
        for (MemoryEntry entry : entries) {
            if (tokenSum + entry.getEstimatedTokens() > maxTokens) {
                break;
            }
            // 更新访问记录
            entry.setLastAccessTime(LocalDateTime.now());
            entry.setAccessCount(entry.getAccessCount() + 1);
            result.add(entry);
            tokenSum += entry.getEstimatedTokens();

            // 同步更新Redis中的访问记录
            try {
                redisTemplate.opsForHash().put(key, entry.getId(),
                        objectMapper.writeValueAsString(entry));
            } catch (JsonProcessingException e) {
                log.warn("Failed to update entry in Redis", e);
            }
        }

        return result;
    }

    @Override
    public void forget(String sessionId, String entryId) {
        String key = buildKey(sessionId);
        redisTemplate.opsForHash().delete(key, entryId);
        log.debug("Short-term memory forgotten: session={}, entry={}", sessionId, entryId);
    }

    @Override
    public void updateWeight(String sessionId, String entryId, double delta) {
        String key = buildKey(sessionId);
        Object raw = redisTemplate.opsForHash().get(key, entryId);
        if (raw != null) {
            try {
                MemoryEntry entry = objectMapper.readValue(raw.toString(), MemoryEntry.class);
                entry.setWeight(entry.getWeight() + delta);
                redisTemplate.opsForHash().put(key, entryId, objectMapper.writeValueAsString(entry));
            } catch (JsonProcessingException e) {
                log.warn("Failed to update memory weight", e);
            }
        }
    }

    @Override
    public void clear(String sessionId) {
        String key = buildKey(sessionId);
        redisTemplate.delete(key);
        log.debug("Short-term memory cleared: session={}", sessionId);
    }

    @Override
    public String getLevelName() {
        return "short_term";
    }

    @Override
    public int size(String sessionId) {
        String key = buildKey(sessionId);
        Long size = redisTemplate.opsForHash().size(key);
        return size != null ? size.intValue() : 0;
    }

    /**
     * 续期会话记忆
     */
    public void renew(String sessionId) {
        String key = buildKey(sessionId);
        int ttlDays = memoryConfig.getShortTerm().getTtlDays();
        redisTemplate.expire(key, Duration.ofDays(ttlDays));
    }

    private String buildKey(String sessionId) {
        return REDIS_KEY_PREFIX + sessionId;
    }
}
