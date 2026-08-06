package com.myagent.core.memory.impl;

import com.myagent.common.util.TokenUtil;
import com.myagent.config.MemoryConfig;
import com.myagent.core.memory.BaseMemory;
import com.myagent.core.memory.MemoryEntry;
import com.myagent.dao.entity.ChatMessage;
import com.myagent.dao.mapper.ChatMessageMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 短期记忆 — MySQL 会话历史适配层。
 *
 * {@code chat_message} 是会话消息的唯一事实来源。控制器负责写入消息，本类只负责
 * 以受限窗口读取、映射和清理该会话历史，避免缓存与数据库的双写不一致。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ShortTermMemory implements BaseMemory {

    private final ChatMessageMapper messageMapper;
    private final MemoryConfig memoryConfig;

    /**
     * 会话消息由 ChatController/ChatService 持久化。本方法保留 BaseMemory 契约，
     * 但不得再次写入，以免同步和流式链路产生重复消息。
     */
    @Override
    public void save(String sessionId, String role, String content) {
        log.trace("Short-term memory write skipped; chat_message is the source of truth: session={}", sessionId);
    }

    @Override
    public void saveAll(String sessionId, List<Map<String, String>> messages) {
        log.trace("Short-term memory batch write skipped; chat_message is the source of truth: session={}", sessionId);
    }

    @Override
    public List<MemoryEntry> recall(String sessionId, int maxTokens) {
        Long numericSessionId = parseSessionId(sessionId);
        if (numericSessionId == null || maxTokens <= 0) {
            return List.of();
        }

        List<ChatMessage> newestFirst = messageMapper.findRecentBySessionId(
                numericSessionId, memoryConfig.getShortTerm().getMaxEntries());
        if (newestFirst.isEmpty()) {
            return List.of();
        }

        // The mapper returns newest first so the token budget preserves the latest turns.
        List<MemoryEntry> selected = new ArrayList<>();
        int tokenSum = 0;
        for (ChatMessage message : newestFirst) {
            MemoryEntry entry = toMemoryEntry(message);
            int entryTokens = entry.getEstimatedTokens();
            if (!selected.isEmpty() && tokenSum + entryTokens > maxTokens) {
                break;
            }
            selected.add(entry);
            tokenSum += entryTokens;
        }

        Collections.reverse(selected);
        return selected;
    }

    @Override
    public void forget(String sessionId, String entryId) {
        Long numericSessionId = parseSessionId(sessionId);
        Long messageId = parseId(entryId);
        if (numericSessionId == null || messageId == null) {
            return;
        }
        messageMapper.deleteBySessionIdAndId(numericSessionId, messageId);
    }

    /**
     * Conversation history is immutable. Weighting is applied in memory while
     * selecting long-term memories rather than mutating persisted chat rows.
     */
    @Override
    public void updateWeight(String sessionId, String entryId, double delta) {
        log.trace("Short-term memory weight is derived at read time: session={}, entry={}", sessionId, entryId);
    }

    @Override
    public void clear(String sessionId) {
        Long numericSessionId = parseSessionId(sessionId);
        if (numericSessionId == null) {
            return;
        }
        messageMapper.deleteBySessionId(numericSessionId);
        log.debug("Short-term memory cleared from database: session={}", sessionId);
    }

    @Override
    public String getLevelName() {
        return "short_term";
    }

    @Override
    public int size(String sessionId) {
        Long numericSessionId = parseSessionId(sessionId);
        if (numericSessionId == null) {
            return 0;
        }
        return Math.toIntExact(messageMapper.countBySessionId(numericSessionId));
    }

    private MemoryEntry toMemoryEntry(ChatMessage message) {
        LocalDateTime createdAt = message.getCreateTime() != null
                ? message.getCreateTime()
                : LocalDateTime.now();
        String content = message.getContent() != null ? message.getContent() : "";
        return MemoryEntry.builder()
                .id(String.valueOf(message.getId()))
                .sessionId(String.valueOf(message.getSessionId()))
                .role(message.getRole())
                .content(content)
                .level("short_term")
                .weight(0.8)
                .createTime(createdAt)
                .lastAccessTime(createdAt)
                .accessCount(1)
                .estimatedTokens(Math.max(1, TokenUtil.estimateTokens(content)))
                .build();
    }

    private Long parseSessionId(String sessionId) {
        return parseId(sessionId);
    }

    private Long parseId(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException e) {
            log.debug("Ignoring non-numeric conversation identifier: {}", value);
            return null;
        }
    }
}
