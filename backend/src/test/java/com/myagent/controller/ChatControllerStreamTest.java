package com.myagent.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.dao.dto.ChatRequest;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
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
        when(agentService.processChatStream(eq("42"), eq("default"), eq("Hello"), any()))
                .thenReturn(new StreamContext(
                        Flux.just("[思考] reason", "answer"),
                        "CHAT", 0.9, null, "test-model"));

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
                .containsEntry("content", "answer");

        verify(chatService).saveMessage(42L, "user", "Hello", null, 0);
        verify(chatService).saveMessage(42L, "assistant", "answer", "CHAT", 0);
    }

    private Map<String, Object> eventAt(List<String> events, int index) throws Exception {
        return objectMapper.readValue(events.get(index), new TypeReference<>() {});
    }
}
