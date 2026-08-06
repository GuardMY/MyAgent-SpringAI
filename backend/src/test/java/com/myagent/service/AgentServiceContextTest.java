package com.myagent.service;

import com.myagent.config.ToolCallingConfig;
import com.myagent.core.context.ContextManager;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.core.memory.MemoryManager;
import com.myagent.core.memory.MemoryEntry;
import com.myagent.core.statistics.TokenStatisticsService;
import com.myagent.service.ToolCallingService.ToolCallingResult;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentServiceContextTest {

    @Test
    void toolOrchestrationReceivesOnlyPriorContext() {
        LlmClientFactory clientFactory = mock(LlmClientFactory.class);
        MemoryManager memoryManager = mock(MemoryManager.class);
        ContextManager contextManager = mock(ContextManager.class);
        TokenStatisticsService tokenStatistics = mock(TokenStatisticsService.class);
        ToolCallingService toolCallingService = mock(ToolCallingService.class);
        BaseLlmClient client = mock(BaseLlmClient.class);

        when(clientFactory.getDefaultClient()).thenReturn(client);
        when(client.getModelName()).thenReturn("test-model");
        when(client.getProviderName()).thenReturn("test-provider");
        when(memoryManager.loadConversationHistory(anyString(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of());
        when(contextManager.buildContext(anyString(), eq("42"), eq("user"), anyList(),
                eq("current question"), eq("test-model")))
                .thenReturn(ContextManager.ContextResult.builder()
                        .messages(List.of(
                                contextMessage("system", "base instructions", "system_prompt"),
                                contextMessage("system", "memory instructions", "memory"),
                                contextMessage("user", "previous question", "history"),
                                contextMessage("user", "current question", "latest")))
                        .build());
        when(toolCallingService.hasAvailableTools()).thenReturn(true);
        when(toolCallingService.executeWithTools(eq(client), eq("test-model"), anyString(),
                eq("current question"), anyList(),
                any(ToolCallingService.ToolCallingOptions.class)))
                .thenReturn(ToolCallingResult.builder()
                        .finalContent("answer")
                        .success(true)
                        .toolCallRecords(List.of())
                        .build());

        AgentService service = new AgentService(clientFactory, memoryManager, contextManager,
                tokenStatistics, toolCallingService, new ToolCallingConfig());
        service.processChat("42", "user", "current question", null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Map<String, String>>> historyCaptor = ArgumentCaptor.forClass(List.class);
        verify(toolCallingService).executeWithTools(eq(client), eq("test-model"), anyString(),
                eq("current question"), historyCaptor.capture(),
                any(ToolCallingService.ToolCallingOptions.class));
        assertThat(historyCaptor.getValue()).containsExactly(
                Map.of("role", "system", "content", "memory instructions"),
                Map.of("role", "user", "content", "previous question"));
    }

    @Test
    void doesNotSendTheCurrentPersistedUserMessageAsHistory() {
        LlmClientFactory clientFactory = mock(LlmClientFactory.class);
        MemoryManager memoryManager = mock(MemoryManager.class);
        ContextManager contextManager = mock(ContextManager.class);
        TokenStatisticsService tokenStatistics = mock(TokenStatisticsService.class);
        ToolCallingService toolCallingService = mock(ToolCallingService.class);
        BaseLlmClient client = mock(BaseLlmClient.class);

        when(clientFactory.getDefaultClient()).thenReturn(client);
        when(client.getModelName()).thenReturn("test-model");
        when(client.getProviderName()).thenReturn("test-provider");
        when(memoryManager.loadConversationHistory("42", 100000)).thenReturn(List.of(
                memoryEntry("1", "assistant", "prior answer", LocalDateTime.of(2026, 8, 5, 10, 0)),
                memoryEntry("2", "user", "current question", LocalDateTime.of(2026, 8, 5, 10, 1))));
        when(contextManager.buildContext(anyString(), eq("42"), eq("user"), anyList(),
                eq("current question"), eq("test-model")))
                .thenReturn(ContextManager.ContextResult.builder()
                        .messages(List.of(contextMessage("user", "current question", "latest")))
                        .build());
        when(toolCallingService.hasAvailableTools()).thenReturn(true);
        when(toolCallingService.executeWithTools(eq(client), eq("test-model"), anyString(),
                eq("current question"), anyList(),
                any(ToolCallingService.ToolCallingOptions.class)))
                .thenReturn(ToolCallingResult.builder().finalContent("answer").success(true)
                        .toolCallRecords(List.of()).build());

        AgentService service = new AgentService(clientFactory, memoryManager, contextManager,
                tokenStatistics, toolCallingService, new ToolCallingConfig());
        service.processChat("42", "user", "current question", null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ContextManager.ContextMessage>> historyCaptor =
                ArgumentCaptor.forClass(List.class);
        verify(contextManager).buildContext(anyString(), eq("42"), eq("user"), historyCaptor.capture(),
                eq("current question"), eq("test-model"));
        assertThat(historyCaptor.getValue()).extracting(ContextManager.ContextMessage::getContent)
                .containsExactly("prior answer");
    }

    private ContextManager.ContextMessage contextMessage(String role, String content, String source) {
        return ContextManager.ContextMessage.builder()
                .role(role)
                .content(content)
                .source(source)
                .build();
    }

    private MemoryEntry memoryEntry(String id, String role, String content, LocalDateTime createTime) {
        return MemoryEntry.builder()
                .id(id)
                .sessionId("42")
                .role(role)
                .content(content)
                .createTime(createTime)
                .lastAccessTime(createTime)
                .estimatedTokens(1)
                .build();
    }
}
