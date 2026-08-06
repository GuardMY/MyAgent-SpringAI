package com.myagent.core.context;

import com.myagent.config.ContextConfig;
import com.myagent.core.memory.MemoryManager;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ContextManagerTest {

    private ContextManager newManager(ContextConfig config,
                                      ContextCompressor compressor,
                                      SessionContextStore store) {
        TokenCounter tokenCounter = new TokenCounter();
        MemoryManager memoryManager = mock(MemoryManager.class);
        when(memoryManager.loadLongTermMemories(anyString(), anyInt())).thenReturn(List.of());
        when(memoryManager.formatAsContext(List.of())).thenReturn("");
        return new ContextManager(config, tokenCounter, compressor, memoryManager, store);
    }

    private ContextManager.ContextMessage message(String role, String content, String source) {
        return ContextManager.ContextMessage.builder()
                .role(role)
                .content(content)
                .priority(50)
                .source(source)
                .build();
    }

    @Test
    void optimizeKeepsOriginalOrderAndAlwaysRetainsLatest() {
        ContextConfig config = new ContextConfig();
        config.setBufferTokens(7000);
        config.setCompressionThreshold(0.8);
        ContextManager manager = newManager(config, mock(ContextCompressor.class),
                new SessionContextStore());

        String big = "历史消息内容".repeat(100); // 约 600 字符 ≈ 400 tokens/条
        List<ContextManager.ContextMessage> history = List.of(
                message("user", big + "u1", "history"),
                message("assistant", big + "a1", "history"),
                message("user", big + "u2", "history"),
                message("assistant", big + "a2", "history"));

        ContextManager.ContextResult result = manager.buildContext(
                "系统提示", "s1", "u1", history, "当前问题", "gpt-4");

        assertThat(result.getMessages()).extracting(ContextManager.ContextMessage::getSource)
                .first().isEqualTo("system_prompt");
        assertThat(result.getMessages()).extracting(ContextManager.ContextMessage::getSource)
                .last().isEqualTo("latest");
        assertThat(result.getMessages()).extracting(ContextManager.ContextMessage::getContent)
                .containsSubsequence("当前问题");

        // 历史必须按原始相对顺序保留（U2 在 A2 之前），不允许按 role 重排
        List<String> contents = result.getMessages().stream()
                .map(ContextManager.ContextMessage::getContent)
                .toList();
        if (contents.contains(big + "u2")) {
            assertThat(contents.indexOf(big + "u2"))
                    .isLessThan(contents.indexOf(big + "a2"));
        }

        // 稳定前缀断点与缓存键
        assertThat(result.getMessages().get(0).isCacheBreakpoint()).isTrue();
        assertThat(result.getCacheKey()).isNotBlank();
    }

    @Test
    void compactionStoresRollingSummaryAndKeepsRecentHistory() {
        ContextConfig config = new ContextConfig();
        config.setBufferTokens(3000);
        config.setCompressionThreshold(0.8);
        ContextCompressor compressor = mock(ContextCompressor.class);
        when(compressor.compress(org.mockito.ArgumentMatchers.anyList()))
                .thenReturn("关键结论：已完成第一轮调研");
        SessionContextStore store = new SessionContextStore();
        ContextManager manager = newManager(config, compressor, store);

        String big = "超长历史内容".repeat(250); // 约 1500 字符 ≈ 1000 tokens/条
        List<ContextManager.ContextMessage> history = List.of(
                message("user", big + "u1", "history"),
                message("assistant", big + "a1", "history"),
                message("user", big + "u2", "history"),
                message("assistant", big + "a2", "history"),
                message("user", big + "u3", "history"));

        ContextManager.ContextResult result = manager.buildContext(
                "系统提示", "s1", "u1", history, "当前问题", "gpt-4");

        assertThat(result.isCompressed()).isTrue();
        assertThat(result.getCompressionSummary()).isEqualTo("关键结论：已完成第一轮调研");
        assertThat(store.getSummary("s1")).contains("关键结论：已完成第一轮调研");

        List<String> sources = result.getMessages().stream()
                .map(ContextManager.ContextMessage::getSource)
                .toList();
        assertThat(sources).containsSubsequence("system_prompt", "compression", "latest");
        // 最近的历史消息应保留且顺序正确
        List<String> contents = result.getMessages().stream()
                .map(ContextManager.ContextMessage::getContent)
                .toList();
        if (contents.contains(big + "u2")) {
            assertThat(contents.indexOf(big + "u2"))
                    .isLessThan(contents.indexOf(big + "a2"));
        }
    }

    @Test
    void nextTurnReusesStoredSummaryInsteadOfCompressingFromScratch() {
        ContextConfig config = new ContextConfig();
        config.setBufferTokens(0);
        config.setCompressionThreshold(0.8);
        ContextCompressor compressor = mock(ContextCompressor.class);
        SessionContextStore store = new SessionContextStore();
        store.setSummary("s1", "上一轮摘要");
        ContextManager manager = newManager(config, compressor, store);

        ContextManager.ContextResult result = manager.buildContext(
                "系统提示", "s1", "u1", List.of(), "当前问题", "gpt-4");

        assertThat(result.getMessages()).extracting(ContextManager.ContextMessage::getSource)
                .contains("compression");
        assertThat(result.getMessages()).extracting(ContextManager.ContextMessage::getContent)
                .anyMatch(content -> content.contains("上一轮摘要"));
    }
}
