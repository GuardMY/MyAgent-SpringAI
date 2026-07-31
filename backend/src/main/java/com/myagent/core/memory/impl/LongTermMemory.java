package com.myagent.core.memory.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.myagent.common.util.TokenUtil;
import com.myagent.config.MemoryConfig;
import com.myagent.core.memory.BaseMemory;
import com.myagent.core.memory.MemoryEntry;
import com.myagent.dao.entity.LongTermMemoryEntity;
import com.myagent.dao.mapper.LongTermMemoryMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 长期记忆 — MySQL持久化存储
 * 存储用户核心偏好、关键问答、知识沉淀，永久存储
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LongTermMemory implements BaseMemory {

    private final LongTermMemoryMapper mapper;
    private final MemoryConfig memoryConfig;

    @Override
    public void save(String sessionId, String role, String content) {
        // 提取user ID (sessionId格式: userId_timestamp 或直接用userId)
        String userId = extractUserId(sessionId);

        LongTermMemoryEntity entity = new LongTermMemoryEntity();
        entity.setUserId(userId);
        entity.setMemoryKey("session_" + sessionId + "_" + UUID.randomUUID().toString().substring(0, 8));
        entity.setContent(content);
        entity.setCategory(determineCategory(content));
        entity.setWeight(0.5); // 初始权重
        entity.setAccessCount(1);
        entity.setArchived(0);
        entity.setCreateTime(LocalDateTime.now());
        entity.setLastAccessTime(LocalDateTime.now());

        mapper.insert(entity);
        log.debug("Long-term memory saved: user={}, key={}, category={}",
                userId, entity.getMemoryKey(), entity.getCategory());
    }

    @Override
    public void saveAll(String sessionId, List<Map<String, String>> messages) {
        for (Map<String, String> msg : messages) {
            save(sessionId, msg.get("role"), msg.get("content"));
        }
    }

    @Override
    public List<MemoryEntry> recall(String sessionId, int maxTokens) {
        String userId = extractUserId(sessionId);

        List<LongTermMemoryEntity> entities = mapper.findTopWeightMemories(userId, 50);

        // 转换为MemoryEntry并排序
        List<MemoryEntry> entries = entities.stream()
                .map(this::toMemoryEntry)
                .sorted(Comparator.comparingDouble(MemoryEntry::getWeight).reversed())
                .collect(Collectors.toList());

        // 按Token限制裁剪
        List<MemoryEntry> result = new ArrayList<>();
        int tokenSum = 0;
        for (MemoryEntry entry : entries) {
            if (tokenSum + entry.getEstimatedTokens() > maxTokens) {
                break;
            }
            // 更新访问记录
            mapper.incrementAccessCount(Long.parseLong(entry.getId()));
            result.add(entry);
            tokenSum += entry.getEstimatedTokens();
        }

        log.debug("Long-term memory recalled: user={}, entries={}, tokens={}",
                userId, result.size(), tokenSum);
        return result;
    }

    @Override
    public void forget(String sessionId, String entryId) {
        try {
            Long id = Long.parseLong(entryId);
            mapper.deleteById(id);
            log.debug("Long-term memory forgotten: id={}", id);
        } catch (NumberFormatException e) {
            log.warn("Invalid long-term memory ID: {}", entryId);
        }
    }

    @Override
    public void updateWeight(String sessionId, String entryId, double delta) {
        try {
            Long id = Long.parseLong(entryId);
            LongTermMemoryEntity entity = mapper.selectById(id);
            if (entity != null) {
                entity.setWeight(Math.min(1.0, Math.max(0.0, entity.getWeight() + delta)));
                mapper.updateById(entity);
            }
        } catch (NumberFormatException e) {
            log.warn("Invalid long-term memory ID: {}", entryId);
        }
    }

    @Override
    public void clear(String sessionId) {
        String userId = extractUserId(sessionId);
        LambdaQueryWrapper<LongTermMemoryEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(LongTermMemoryEntity::getUserId, userId);
        mapper.delete(wrapper);
        log.debug("Long-term memory cleared: user={}", userId);
    }

    @Override
    public String getLevelName() {
        return "long_term";
    }

    @Override
    public int size(String sessionId) {
        String userId = extractUserId(sessionId);
        LambdaQueryWrapper<LongTermMemoryEntity> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(LongTermMemoryEntity::getUserId, userId);
        return Math.toIntExact(mapper.selectCount(wrapper));
    }

    /**
     * 归档过期记忆
     */
    public void archiveStaleMemories() {
        LocalDateTime threshold = LocalDateTime.now()
                .minusDays(memoryConfig.getLongTerm().getArchiveThresholdDays());

        List<LongTermMemoryEntity> staleMemories = mapper.findLowWeightStaleMemories("default", threshold, 100);

        for (LongTermMemoryEntity entity : staleMemories) {
            entity.setArchived(1);
            mapper.updateById(entity);
        }

        log.info("Archived {} stale long-term memories", staleMemories.size());
    }

    /**
     * 按分类查询记忆
     */
    public List<MemoryEntry> findByCategory(String userId, String category) {
        return mapper.findByCategory(userId, category).stream()
                .map(this::toMemoryEntry)
                .collect(Collectors.toList());
    }

    private MemoryEntry toMemoryEntry(LongTermMemoryEntity entity) {
        return MemoryEntry.builder()
                .id(String.valueOf(entity.getId()))
                .sessionId(entity.getUserId())
                .role("memory")
                .content(entity.getContent())
                .level("long_term")
                .weight(entity.getWeight())
                .createTime(entity.getCreateTime())
                .lastAccessTime(entity.getLastAccessTime())
                .accessCount(entity.getAccessCount())
                .category(entity.getCategory())
                .estimatedTokens(TokenUtil.estimateTokens(entity.getContent()))
                .build();
    }

    private String extractUserId(String sessionId) {
        if (sessionId == null) return "default";
        // sessionId格式: userId_timestamp 或直接用userId
        int idx = sessionId.lastIndexOf('_');
        if (idx > 0 && idx < sessionId.length() - 1) {
            String maybeTimestamp = sessionId.substring(idx + 1);
            if (maybeTimestamp.matches("\\d{13}")) {
                return sessionId.substring(0, idx);
            }
        }
        return sessionId;
    }

    private String determineCategory(String content) {
        if (content == null || content.isBlank()) return "general";
        String lower = content.toLowerCase();
        if (lower.contains("喜欢") || lower.contains("偏好") || lower.contains("习惯")) {
            return "preference";
        }
        if (lower.contains("任务") || lower.contains("执行") || lower.contains("完成")) {
            return "task";
        }
        if (lower.contains("什么是") || lower.contains("如何") || lower.contains("知识")) {
            return "knowledge";
        }
        return "interaction";
    }
}
