package com.myagent.core.context;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 会话级上下文状态 — Redis 实现，本地内存兜底。
 *
 * 只保存“压缩后的滚动摘要”这类高信号中间产物，不保存完整对话历史；
 * 完整历史仍以 chat_message 表为准。这样长会话每轮不需要从零开始重新压缩，
 * 同时摘要作为稳定块放在 memory 之后，避免破坏 system/memory 的缓存前缀。
 *
 * Redis 是多实例共享的事实源；Redis 不可用时降级到 JVM 内存并告警，
 * 保证服务可用（此时摘要只在当前实例内可见）。
 */
@Slf4j
@Component
public class SessionContextStore {

    private static final String REDIS_KEY_PREFIX = "myagent:context:summary:";
    private static final long TTL_HOURS = 24;

    private final StringRedisTemplate redisTemplate;

    /** 会话状态 */
    private static final class State {
        private final String summary;
        private final long updatedAt;

        private State(String summary, long updatedAt) {
            this.summary = summary;
            this.updatedAt = updatedAt;
        }
    }

    private final Map<String, State> states = new ConcurrentHashMap<>();

    /** 最多保留的会话状态数，超过后按最久未更新淘汰 */
    private static final int MAX_SESSIONS = 10_000;

    /** 状态保留时长 */
    private static final long MAX_AGE_MS = 24 * 60 * 60 * 1000L;

    @Autowired
    public SessionContextStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /** Test-friendly constructor for environments without Redis. */
    public SessionContextStore() {
        this.redisTemplate = null;
    }

    public Optional<String> getSummary(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }
        if (redisTemplate != null) {
            try {
                String value = redisTemplate.opsForValue()
                        .get(REDIS_KEY_PREFIX + sessionId);
                if (value != null && !value.isBlank()) {
                    return Optional.of(value);
                }
            } catch (RuntimeException e) {
                log.warn("SessionContextStore Redis read failed, using local fallback: {}",
                        e.getMessage());
            }
        }
        State state = states.get(sessionId);
        if (state == null) {
            return Optional.empty();
        }
        if (System.currentTimeMillis() - state.updatedAt > MAX_AGE_MS) {
            states.remove(sessionId, state);
            return Optional.empty();
        }
        return Optional.ofNullable(state.summary);
    }

    public void setSummary(String sessionId, String summary) {
        if (sessionId == null || sessionId.isBlank() || summary == null || summary.isBlank()) {
            return;
        }
        states.put(sessionId, new State(summary, System.currentTimeMillis()));
        evictIfNeeded();
        if (redisTemplate != null) {
            try {
                redisTemplate.opsForValue().set(
                        REDIS_KEY_PREFIX + sessionId, summary, TTL_HOURS, TimeUnit.HOURS);
            } catch (RuntimeException e) {
                log.warn("SessionContextStore Redis write failed, keeping local copy: {}",
                        e.getMessage());
            }
        }
    }

    public void clear(String sessionId) {
        if (sessionId != null) {
            states.remove(sessionId);
            if (redisTemplate != null) {
                try {
                    redisTemplate.delete(REDIS_KEY_PREFIX + sessionId);
                } catch (RuntimeException e) {
                    log.warn("SessionContextStore Redis delete failed: {}", e.getMessage());
                }
            }
        }
    }

    public int size() {
        return states.size();
    }

    private void evictIfNeeded() {
        if (states.size() <= MAX_SESSIONS) {
            return;
        }
        states.entrySet().stream()
                .min(Map.Entry.comparingByValue(
                        (a, b) -> Long.compare(a.updatedAt, b.updatedAt)))
                .ifPresent(entry -> {
                    states.remove(entry.getKey(), entry.getValue());
                    log.debug("SessionContextStore evicted oldest session: {}", entry.getKey());
                });
    }
}
