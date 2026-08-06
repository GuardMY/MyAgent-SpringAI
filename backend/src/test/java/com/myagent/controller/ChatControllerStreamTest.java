package com.myagent.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.dao.dto.ChatRequest;
import com.myagent.dao.dto.ChatResponse;
import com.myagent.dao.entity.ChatMessage;
import com.myagent.dao.entity.ChatSession;
import com.myagent.service.AgentService;
import com.myagent.service.ChatService;
import com.myagent.service.StreamContext;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import reactor.core.publisher.Flux;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatControllerStreamTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void separatesReasoningFromPersistedAndCompletedContent() throws Exception {
        AgentService agentService = mock(AgentService.class);
        ChatService chatService = mock(ChatService.class);
        ChatController controller = new ChatController(agentService, chatService);

        ChatSession session = new ChatSession();
        session.setId(42L);
        session.setSessionName("New chat");
        session.setUserId("default");
        session.setStatus("active");
        when(chatService.createSession(any(), any())).thenReturn(session);
        ChatMessage savedMessage = new ChatMessage();
        savedMessage.setId(99L);
        when(chatService.saveMessage(eq(42L), eq("assistant"), any(), any(), anyInt(), any()))
                .thenReturn(savedMessage);
        when(agentService.processChatStream(eq("42"), eq("default"), eq("Hello"), any()))
                .thenReturn(new StreamContext(
                        Flux.just("[思考] reason", "answer"),
                        "test-model"));

        ChatRequest request = new ChatRequest();
        request.setMessage("Hello");

        // 手动 SSE 输出：每个事件形如 data:{json}\n\n
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        StreamingResponseBody body = controller.sendMessageStream(
                request, new MockHttpServletResponse());
        body.writeTo(out);

        List<String> events = Arrays.stream(out.toString(StandardCharsets.UTF_8).split("\n\n"))
                .map(line -> line.startsWith("data:") ? line.substring(5).trim() : "")
                .filter(s -> !s.isEmpty())
                .toList();

        assertThat(events).hasSize(4);
        assertThat(eventAt(events, 0)).containsEntry("type", "session");
        assertThat(eventAt(events, 0)).containsEntry("sessionId", 42);
        assertThat(eventAt(events, 1)).containsEntry("type", "reasoning")
                .containsEntry("content", "reason");
        assertThat(eventAt(events, 2)).containsEntry("type", "content")
                .containsEntry("content", "answer");
        assertThat(eventAt(events, 3)).containsEntry("type", "complete")
                .containsEntry("content", "answer")
                .containsEntry("tokenUsage", Map.of(
                        "promptTokens", 0,
                        "completionTokens", 0,
                        "totalTokens", 0,
                        "cachedTokens", 0,
                        "cacheWriteTokens", 0
                ));

        verify(chatService).saveMessage(42L, "user", "Hello", null, 0, null);
        verify(chatService).saveMessage(42L, "assistant", "answer", null, 0,
                "{\"reasoning\":\"reason\"}");
        verify(chatService, never()).saveToolCallRecords(any(), any(), any());
    }

    @Test
    void persistsAndReturnsRealTokenUsageFromStreamContext() throws Exception {
        AgentService agentService = mock(AgentService.class);
        ChatService chatService = mock(ChatService.class);
        ChatController controller = new ChatController(agentService, chatService);

        ChatSession session = new ChatSession();
        session.setId(7L);
        session.setSessionName("New chat");
        session.setUserId("default");
        session.setStatus("active");
        when(chatService.createSession(any(), any())).thenReturn(session);
        ChatMessage savedMessage = new ChatMessage();
        savedMessage.setId(11L);
        when(chatService.saveMessage(eq(7L), eq("assistant"), any(), any(), anyInt(), any()))
                .thenReturn(savedMessage);
        when(agentService.processChatStream(eq("7"), eq("default"), eq("Hello"), any()))
                .thenReturn(new StreamContext(
                        Flux.just("answer"),
                        "test-model",
                        new AtomicLong(10),
                        new AtomicLong(5),
                        new AtomicLong(15),
                        new AtomicLong(2),
                        new AtomicLong(1)));

        ChatRequest request = new ChatRequest();
        request.setMessage("Hello");

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        StreamingResponseBody body = controller.sendMessageStream(
                request, new MockHttpServletResponse());
        body.writeTo(out);

        List<String> events = Arrays.stream(out.toString(StandardCharsets.UTF_8).split("\n\n"))
                .map(line -> line.startsWith("data:") ? line.substring(5).trim() : "")
                .filter(s -> !s.isEmpty())
                .toList();

        assertThat(eventAt(events, 2)).containsEntry("type", "complete")
                .containsEntry("tokenUsage", Map.of(
                        "promptTokens", 10,
                        "completionTokens", 5,
                        "totalTokens", 15,
                        "cachedTokens", 2,
                        "cacheWriteTokens", 1
                ));

        verify(chatService).saveMessage(eq(7L), eq("assistant"), eq("answer"),
                eq(null), eq(15), isNull());
        verify(chatService, never()).saveToolCallRecords(any(), any(), any());
    }

    @Test
    void persistsToolEvidenceToDedicatedTableForHistory() throws Exception {
        AgentService agentService = mock(AgentService.class);
        ChatService chatService = mock(ChatService.class);
        ChatController controller = new ChatController(agentService, chatService);

        ChatSession session = new ChatSession();
        session.setId(42L);
        session.setSessionName("New chat");
        session.setUserId("default");
        session.setStatus("active");
        when(chatService.createSession(any(), any())).thenReturn(session);
        ChatMessage savedMessage = new ChatMessage();
        savedMessage.setId(99L);
        when(chatService.saveMessage(eq(42L), eq("assistant"), any(), any(), anyInt(), any()))
                .thenReturn(savedMessage);
        when(agentService.processChatStream(eq("42"), eq("default"), eq("Hello"), any()))
                .thenReturn(new StreamContext(
                        Flux.just("[EVENT]{\"type\":\"tool_result\",\"round\":1,\"name\":\"web_search\","
                                        + "\"arguments\":{\"query\":\"hello\"},"
                                        + "\"success\":true,\"durationMs\":12,\"evidenceFound\":false,"
                                        + "\"resultCount\":10,\"relevantCount\":0,\"result\":\"found\"}",
                                "answer"),
                        "test-model"));

        ChatRequest request = new ChatRequest();
        request.setMessage("Hello");

        StreamingResponseBody body = controller.sendMessageStream(
                request, new MockHttpServletResponse());
        body.writeTo(new ByteArrayOutputStream());

        verify(chatService).saveMessage(eq(42L), eq("assistant"), eq("answer"),
                eq(null), eq(0), isNull());

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<List<ChatResponse.ToolCallInfo>> captor =
                org.mockito.ArgumentCaptor.forClass(List.class);
        verify(chatService).saveToolCallRecords(eq(42L), eq(99L), captor.capture());

        List<ChatResponse.ToolCallInfo> toolCalls = captor.getValue();
        assertThat(toolCalls).hasSize(1);
        ChatResponse.ToolCallInfo call = toolCalls.get(0);
        assertThat(call.getToolName()).isEqualTo("web_search");
        assertThat(call.getArguments()).isEqualTo("{\"query\":\"hello\"}");
        assertThat(call.getResult()).isEqualTo("found");
        assertThat(call.isSuccess()).isTrue();
        assertThat(call.getDurationMs()).isEqualTo(12);
        assertThat(call.getRound()).isEqualTo(1);
        assertThat(call.getEvidenceFound()).isFalse();
        assertThat(call.getResultCount()).isEqualTo(10);
        assertThat(call.getRelevantCount()).isZero();
    }

    private Map<String, Object> eventAt(List<String> events, int index) throws Exception {
        return objectMapper.readValue(events.get(index), new TypeReference<>() {});
    }
}
