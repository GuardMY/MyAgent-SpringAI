package com.myagent.controller;

import com.myagent.dao.dto.ApiResponse;
import com.myagent.dao.dto.ChatRequest;
import com.myagent.dao.dto.ChatResponse;
import com.myagent.dao.entity.ChatMessage;
import com.myagent.dao.entity.ChatSession;
import com.myagent.service.AgentService;
import com.myagent.service.ChatService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

/**
 * 对话控制器
 */
@Slf4j
@RestController
@RequestMapping("/api/chat")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
public class ChatController {

    private final AgentService agentService;
    private final ChatService chatService;

    /**
     * 发送同步对话
     */
    @PostMapping("/send")
    public ApiResponse<ChatResponse> sendMessage(@Valid @RequestBody ChatRequest request) {
        log.info("Chat request: session={}, stream={}, msg preview: {}",
                request.getSessionId(), request.getStream(),
                request.getMessage().substring(0, Math.min(50, request.getMessage().length())));

        // 如果没有会话ID，创建新会话
        Long sessionId = request.getSessionId();
        if (sessionId == null) {
            ChatSession session = chatService.createSession(
                    request.getUserId(), request.getModel());
            sessionId = session.getId();
        }

        // 保存用户消息
        chatService.saveMessage(sessionId, "user", request.getMessage(), null, 0);

        // 调用Agent处理
        ChatResponse response = agentService.processChat(
                String.valueOf(sessionId),
                request.getUserId(),
                request.getMessage(),
                request.getModel());

        response.setSessionId(sessionId);

        // 保存AI回复
        if (response.getContent() != null) {
            chatService.saveMessage(sessionId, "assistant", response.getContent(),
                    response.getIntentType(),
                    response.getTokenUsage() != null ? (int) response.getTokenUsage().getTotalTokens() : 0);
        }

        return ApiResponse.success(response);
    }

    /**
     * 发送流式对话 (SSE)
     */
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<String> sendMessageStream(@RequestBody ChatRequest request) {
        log.info("Stream chat request: session={}, msg: {}",
                request.getSessionId(),
                request.getMessage().substring(0, Math.min(50, request.getMessage().length())));

        Long sessionId = request.getSessionId();
        if (sessionId == null) {
            ChatSession session = chatService.createSession(
                    request.getUserId(), request.getModel());
            sessionId = session.getId();
        }

        // 保存用户消息
        chatService.saveMessage(sessionId, "user", request.getMessage(), null, 0);

        return agentService.processChatStream(
                String.valueOf(sessionId),
                request.getUserId(),
                request.getMessage(),
                request.getModel());
    }

    /**
     * 获取会话列表
     */
    @GetMapping("/sessions")
    public ApiResponse<List<ChatSession>> getSessions(
            @RequestParam(defaultValue = "default") String userId) {
        List<ChatSession> sessions = chatService.getSessions(userId);
        return ApiResponse.success(sessions);
    }

    /**
     * 创建新会话
     */
    @PostMapping("/sessions")
    public ApiResponse<ChatSession> createSession(@RequestBody Map<String, String> body) {
        String userId = body.getOrDefault("userId", "default");
        String model = body.getOrDefault("model", null);
        ChatSession session = chatService.createSession(userId, model);
        return ApiResponse.success(session);
    }

    /**
     * 获取会话消息
     */
    @GetMapping("/sessions/{sessionId}/messages")
    public ApiResponse<List<ChatMessage>> getMessages(
            @PathVariable Long sessionId,
            @RequestParam(defaultValue = "50") int limit) {
        List<ChatMessage> messages = chatService.getSessionMessages(sessionId, limit);
        return ApiResponse.success(messages);
    }

    /**
     * 删除会话
     */
    @DeleteMapping("/sessions/{sessionId}")
    public ApiResponse<Void> deleteSession(@PathVariable Long sessionId) {
        chatService.deleteSession(sessionId);
        return ApiResponse.success();
    }
}
