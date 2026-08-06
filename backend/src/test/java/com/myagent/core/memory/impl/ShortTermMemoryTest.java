package com.myagent.core.memory.impl;

import com.myagent.config.MemoryConfig;
import com.myagent.core.memory.MemoryEntry;
import com.myagent.dao.entity.ChatMessage;
import com.myagent.dao.mapper.ChatMessageMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ShortTermMemoryTest {

    @Test
    void readsNewestWindowAndReturnsItInConversationOrder() {
        ChatMessageMapper mapper = mock(ChatMessageMapper.class);
        MemoryConfig config = new MemoryConfig();
        config.getShortTerm().setMaxEntries(3);
        ShortTermMemory memory = new ShortTermMemory(mapper, config);

        LocalDateTime base = LocalDateTime.of(2026, 8, 5, 10, 0);
        ChatMessage oldest = message(11L, 42L, "user", "first", base);
        ChatMessage middle = message(12L, 42L, "assistant", "second", base.plusSeconds(1));
        ChatMessage newest = message(13L, 42L, "user", "third", base.plusSeconds(2));
        when(mapper.findRecentBySessionId(42L, 3)).thenReturn(List.of(newest, middle, oldest));

        List<MemoryEntry> entries = memory.recall("42", 1_000);

        assertThat(entries).extracting(MemoryEntry::getId).containsExactly("11", "12", "13");
        assertThat(entries).extracting(MemoryEntry::getRole)
                .containsExactly("user", "assistant", "user");
        assertThat(entries).allSatisfy(entry -> {
            assertThat(entry.getLevel()).isEqualTo("short_term");
            assertThat(entry.getEstimatedTokens()).isPositive();
        });
    }

    @Test
    void keepsTheLatestMessageWhenTheTokenBudgetIsTight() {
        ChatMessageMapper mapper = mock(ChatMessageMapper.class);
        MemoryConfig config = new MemoryConfig();
        ShortTermMemory memory = new ShortTermMemory(mapper, config);
        ChatMessage newest = message(13L, 42L, "user", "latest message", LocalDateTime.now());
        ChatMessage older = message(12L, 42L, "assistant", "older message", LocalDateTime.now().minusSeconds(1));
        when(mapper.findRecentBySessionId(42L, 500)).thenReturn(List.of(newest, older));

        List<MemoryEntry> entries = memory.recall("42", 1);

        assertThat(entries).extracting(MemoryEntry::getId).containsExactly("13");
    }

    @Test
    void neverWritesDuplicateChatMessages() {
        ChatMessageMapper mapper = mock(ChatMessageMapper.class);
        ShortTermMemory memory = new ShortTermMemory(mapper, new MemoryConfig());

        memory.save("42", "user", "hello");
        memory.saveAll("42", List.of(java.util.Map.of("role", "assistant", "content", "answer")));

        verifyNoInteractions(mapper);
    }

    @Test
    void ignoresNonNumericSessionIdsAndDeletesOnlyTheRequestedMessage() {
        ChatMessageMapper mapper = mock(ChatMessageMapper.class);
        ShortTermMemory memory = new ShortTermMemory(mapper, new MemoryConfig());

        assertThat(memory.recall("not-a-session", 100)).isEmpty();
        memory.forget("42", "13");
        memory.clear("42");

        verify(mapper).deleteBySessionIdAndId(42L, 13L);
        verify(mapper).deleteBySessionId(42L);
    }

    private ChatMessage message(Long id, Long sessionId, String role, String content, LocalDateTime createTime) {
        ChatMessage message = new ChatMessage();
        message.setId(id);
        message.setSessionId(sessionId);
        message.setRole(role);
        message.setContent(content);
        message.setCreateTime(createTime);
        return message;
    }
}
