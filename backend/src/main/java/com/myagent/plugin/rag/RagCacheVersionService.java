package com.myagent.plugin.rag;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Monotonic corpus generation used in RAG cache keys.
 *
 * <p>Redis is the shared source of truth when available.  A local generation
 * keeps the application usable during a temporary Redis outage; cache reads
 * are still fail-open and simply become less effective until Redis recovers.</p>
 */
@Slf4j
@Service
public class RagCacheVersionService {

    private static final String REDIS_KEY = "myagent:rag:corpus-generation";

    private final AtomicLong localGeneration = new AtomicLong(0);
    private final StringRedisTemplate redisTemplate;

    @Autowired
    public RagCacheVersionService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /** Test-friendly constructor for environments without Redis. */
    public RagCacheVersionService() {
        this.redisTemplate = null;
    }

    /** Return the current global corpus generation. */
    public long currentVersion() {
        if (redisTemplate != null) {
            try {
                String value = redisTemplate.opsForValue().get(REDIS_KEY);
                if (value != null) {
                    long parsed = Long.parseLong(value);
                    return localGeneration.accumulateAndGet(parsed, Math::max);
                }
            } catch (RuntimeException e) {
                log.trace("RAG corpus generation read failed; using local fallback: {}", e.getMessage());
            }
        }
        return localGeneration.get();
    }

    /** Increment the generation after an index mutation. */
    public long bump() {
        long next = localGeneration.incrementAndGet();
        if (redisTemplate != null) {
            try {
                Long shared = redisTemplate.opsForValue().increment(REDIS_KEY);
                if (shared != null) {
                    next = localGeneration.accumulateAndGet(shared, Math::max);
                }
            } catch (RuntimeException e) {
                log.trace("RAG corpus generation update failed; using local fallback: {}", e.getMessage());
            }
        }
        return next;
    }

    /** Alias useful at KB/document mutation call sites. */
    public long bump(Long ignoredKnowledgeBaseId) {
        return bump();
    }
}
