package com.myagent.plugin.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 大工具结果暂存区 — “结果不进窗口，需要时再取回”。
 *
 * 工具结果超过阈值时，完整内容先存到这里，进入模型上下文的只有前缀预览 +
 * result_id。模型需要细节时通过 tool_result_lookup 按需取回。
 * 这是对 Anthropic tool-result clearing 思路的本地实现：旧结果可以随时清理，
 * 需要时重新读取，而不是让大文件内容常驻上下文。
 *
 * Redis 是多实例共享的事实源（TTL 30 分钟）；Redis 不可用时降级到 JVM 内存，
 * 保证工具编排在临时故障期间仍可用。
 */
@Slf4j
@Component
public class ToolResultStore {

    public record StoredResult(String id, String content, Map<String, Object> metadata,
                               Instant createdAt) {
    }

    /** Redis 持久化结构（createdAt 用 epoch millis，避免 Instant 序列化依赖） */
    private record PersistedResult(String content, Map<String, Object> metadata,
                                   long createdAtEpochMillis) {
    }

    private static final String REDIS_KEY_PREFIX = "myagent:toolresult:";
    private static final long TTL_MINUTES = 30;

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final Map<String, StoredResult> localStore = new ConcurrentHashMap<>();

    /** 最多保留的结果数，超过后淘汰最旧（仅本地兜底时生效） */
    private static final int MAX_ENTRIES = 512;

    /** 单条结果最长保留时间 */
    private static final Duration TTL = Duration.ofMinutes(TTL_MINUTES);

    /** 单条结果最大字节数（防止把超大文件复制进内存） */
    private static final int MAX_CONTENT_CHARS = 200_000;

    @Autowired
    public ToolResultStore(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    /** Test-friendly constructor for environments without Redis. */
    public ToolResultStore() {
        this(null, new ObjectMapper());
    }

    public String store(String content, Map<String, Object> metadata) {
        if (content == null || content.isBlank()) {
            return null;
        }
        String id = "tr_" + UUID.randomUUID().toString().substring(0, 12);
        String capped = content.length() > MAX_CONTENT_CHARS
                ? content.substring(0, MAX_CONTENT_CHARS)
                : content;
        Map<String, Object> safeMetadata = metadata == null
                ? Map.of()
                : Map.copyOf(metadata);
        StoredResult result = new StoredResult(
                id, capped, safeMetadata, Instant.now());
        localStore.put(id, result);
        evictIfNeeded();

        if (redisTemplate != null) {
            try {
                PersistedResult persisted = new PersistedResult(
                        capped, safeMetadata, result.createdAt().toEpochMilli());
                redisTemplate.opsForValue().set(
                        REDIS_KEY_PREFIX + id,
                        objectMapper.writeValueAsString(persisted),
                        TTL_MINUTES, TimeUnit.MINUTES);
            } catch (Exception e) {
                log.warn("ToolResultStore Redis write failed, keeping local copy: {}",
                        e.getMessage());
            }
        }
        log.debug("ToolResultStore stored: id={}, chars={}, redis={}",
                id, capped.length(), redisTemplate != null);
        return id;
    }

    public Optional<StoredResult> get(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        if (redisTemplate != null) {
            try {
                String json = redisTemplate.opsForValue().get(REDIS_KEY_PREFIX + id);
                if (json != null) {
                    PersistedResult persisted = objectMapper.readValue(json, PersistedResult.class);
                    StoredResult remote = new StoredResult(
                            id,
                            persisted.content(),
                            persisted.metadata() == null ? Map.of() : persisted.metadata(),
                            Instant.ofEpochMilli(persisted.createdAtEpochMillis()));
                    if (!expired(remote)) {
                        return Optional.of(remote);
                    }
                    redisTemplate.delete(REDIS_KEY_PREFIX + id);
                    return Optional.empty();
                }
            } catch (Exception e) {
                log.warn("ToolResultStore Redis read failed, using local fallback: {}",
                        e.getMessage());
            }
        }

        StoredResult local = localStore.get(id);
        if (local == null) {
            return Optional.empty();
        }
        if (expired(local)) {
            localStore.remove(id, local);
            return Optional.empty();
        }
        return Optional.of(local);
    }

    public Optional<String> retrieve(String id) {
        return get(id).map(StoredResult::content);
    }

    public int size() {
        return localStore.size();
    }

    public void clear() {
        localStore.clear();
        if (redisTemplate != null) {
            try {
                Set<String> keys = redisTemplate.keys(REDIS_KEY_PREFIX + "*");
                if (keys != null && !keys.isEmpty()) {
                    redisTemplate.delete(keys);
                }
            } catch (RuntimeException e) {
                log.warn("ToolResultStore Redis clear failed: {}", e.getMessage());
            }
        }
    }

    private boolean expired(StoredResult result) {
        return Duration.between(result.createdAt(), Instant.now()).compareTo(TTL) > 0;
    }

    private void evictIfNeeded() {
        if (localStore.size() <= MAX_ENTRIES) {
            return;
        }
        localStore.entrySet().stream()
                .min(Map.Entry.comparingByValue(
                        (a, b) -> a.createdAt().compareTo(b.createdAt())))
                .ifPresent(entry -> {
                    localStore.remove(entry.getKey(), entry.getValue());
                    log.debug("ToolResultStore evicted oldest local result: {}", entry.getKey());
                });
    }
}
