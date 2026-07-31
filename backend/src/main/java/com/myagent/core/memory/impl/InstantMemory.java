package com.myagent.core.memory.impl;

import com.myagent.common.util.TokenUtil;
import com.myagent.config.MemoryConfig;
import com.myagent.core.memory.BaseMemory;
import com.myagent.core.memory.MemoryEntry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 瞬时记忆 — JVM内存级存储
 * 存储当前会话实时对话片段，会话结束自动清空
 */
@Slf4j
@Component
public class InstantMemory implements BaseMemory {

    private final MemoryConfig memoryConfig;

    /** 会话ID -> 记忆列表 (线程安全) */
    private final Map<String, List<MemoryEntry>> memoryStore = new ConcurrentHashMap<>();

    public InstantMemory(MemoryConfig memoryConfig) {
        this.memoryConfig = memoryConfig;
    }

    @Override
    public void save(String sessionId, String role, String content) {
        List<MemoryEntry> entries = memoryStore.computeIfAbsent(sessionId, k -> new ArrayList<>());

        // 检查容量限制
        int maxSize = memoryConfig.getInstant().getMaxSize();
        if (entries.size() >= maxSize) {
            // 移除最旧的条目
            entries.remove(0);
        }

        MemoryEntry entry = MemoryEntry.builder()
                .id(UUID.randomUUID().toString())
                .sessionId(sessionId)
                .role(role)
                .content(content)
                .level("instant")
                .weight(1.0)
                .createTime(LocalDateTime.now())
                .lastAccessTime(LocalDateTime.now())
                .accessCount(1)
                .estimatedTokens(TokenUtil.estimateTokens(content))
                .build();

        entries.add(entry);
        log.debug("Instant memory saved: session={}, role={}, tokens={}",
                sessionId, role, entry.getEstimatedTokens());
    }

    @Override
    public void saveAll(String sessionId, List<Map<String, String>> messages) {
        for (Map<String, String> msg : messages) {
            save(sessionId, msg.get("role"), msg.get("content"));
        }
    }

    @Override
    public List<MemoryEntry> recall(String sessionId, int maxTokens) {
        List<MemoryEntry> entries = memoryStore.getOrDefault(sessionId, List.of());

        // 按创建时间排序，限制Token总量
        List<MemoryEntry> result = new ArrayList<>();
        int tokenSum = 0;
        for (MemoryEntry entry : entries) {
            if (tokenSum + entry.getEstimatedTokens() > maxTokens) {
                break;
            }
            entry.setLastAccessTime(LocalDateTime.now());
            entry.setAccessCount(entry.getAccessCount() + 1);
            result.add(entry);
            tokenSum += entry.getEstimatedTokens();
        }

        return result;
    }

    @Override
    public void forget(String sessionId, String entryId) {
        List<MemoryEntry> entries = memoryStore.get(sessionId);
        if (entries != null) {
            entries.removeIf(e -> e.getId().equals(entryId));
        }
    }

    @Override
    public void updateWeight(String sessionId, String entryId, double delta) {
        List<MemoryEntry> entries = memoryStore.get(sessionId);
        if (entries != null) {
            entries.stream()
                    .filter(e -> e.getId().equals(entryId))
                    .findFirst()
                    .ifPresent(e -> e.setWeight(e.getWeight() + delta));
        }
    }

    @Override
    public void clear(String sessionId) {
        memoryStore.remove(sessionId);
        log.debug("Instant memory cleared: session={}", sessionId);
    }

    @Override
    public String getLevelName() {
        return "instant";
    }

    @Override
    public int size(String sessionId) {
        return memoryStore.getOrDefault(sessionId, List.of()).size();
    }

    /**
     * 清理所有过期会话 (会话结束后调用)
     */
    public void cleanup() {
        int before = memoryStore.size();
        // 保留最近活跃的会话，清除过期会话
        memoryStore.entrySet().removeIf(entry -> {
            List<MemoryEntry> entries = entry.getValue();
            if (entries.isEmpty()) return true;
            // 30分钟无访问则清除
            MemoryEntry last = entries.get(entries.size() - 1);
            return last.getLastAccessTime().plusMinutes(30).isBefore(LocalDateTime.now());
        });
        log.debug("Instant memory cleanup: {} -> {} sessions", before, memoryStore.size());
    }
}
