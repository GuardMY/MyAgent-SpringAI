package com.myagent.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.dao.dto.ApiResponse;
import com.myagent.dao.dto.ChatRequest;
import com.myagent.dao.dto.ChatResponse;
import com.myagent.dao.entity.ChatMessage;
import com.myagent.dao.entity.ChatSession;
import com.myagent.service.AgentService;
import com.myagent.service.ChatService;
import com.myagent.service.StreamContext;
import com.myagent.service.ToolCallingService;
import com.myagent.plugin.auth.AuthenticationContext;
import com.myagent.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 对话控制器
 */
@Slf4j
@RestController
@RequestMapping("/api/chat")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
public class ChatController {

    private static final String THINKING_PREFIX = "[思考] ";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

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

        String userId = AuthenticationContext.currentUserIdOr(request.getUserId());
        request.setUserId(userId);

        // 如果没有会话ID，创建新会话
        Long sessionId = request.getSessionId();
        if (sessionId == null) {
            ChatSession session = chatService.createSession(
                    userId, request.getModel());
            sessionId = session.getId();
        } else {
            assertSessionOwner(sessionId, userId);
        }

        // 保存用户消息
        chatService.saveMessage(sessionId, "user", request.getMessage(), null, 0, null);

        // 调用Agent处理
        ChatResponse response = agentService.processChat(
                String.valueOf(sessionId),
                userId,
                request.getMessage(),
                request.getModel());

        response.setSessionId(sessionId);

        // 保存AI回复
        if (response.getContent() != null) {
            ChatMessage savedMessage = chatService.saveMessage(sessionId, "assistant", response.getContent(),
                    response.getIntentType(),
                    response.getTokenUsage() != null ? (int) response.getTokenUsage().getTotalTokens() : 0,
                    null);
            chatService.saveToolCallRecords(sessionId, savedMessage.getId(), response.getToolCalls());
        }

        return ApiResponse.success(response);
    }

    /**
     * 发送流式对话 (SSE)
     *
     * 手动流式写出：每个 SSE 事件单次 write + flush，避免 Spring SSE writer
     * 将事件拆成 data:/json/\r\n\r\n 多段 write，经 nginx/TCP 转发时可能分帧，
     * 导致客户端标准 SSE 解析丢失事件。
     *
     * SSE 事件序列：session → [tool_call/status/tool_result/reasoning/content]* → complete
     */
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public StreamingResponseBody sendMessageStream(@RequestBody ChatRequest request,
                                                   HttpServletResponse response) {
        log.info("Stream chat request: session={}, msg: {}",
                request.getSessionId(),
                request.getMessage().substring(0, Math.min(50, request.getMessage().length())));

        String userId = AuthenticationContext.currentUserIdOr(request.getUserId());
        request.setUserId(userId);

        // 1. 创建或复用会话
        Long sessionId = request.getSessionId();
        ChatSession createdSession = null;
        if (sessionId == null) {
            createdSession = chatService.createSession(
                    userId, request.getModel());
            sessionId = createdSession.getId();
        } else {
            assertSessionOwner(sessionId, userId);
        }

        // 2. 保存用户消息
        chatService.saveMessage(sessionId, "user", request.getMessage(), null, 0, null);

        // 3. 获取流式上下文（意图识别 + 上下文构建 + LLM 流）
        StreamContext ctx = agentService.processChatStream(
                String.valueOf(sessionId),
                userId,
                request.getMessage(),
                request.getModel());

        // 4. 累积完整内容用于流式结束后的 DB 持久化
        //    注意：onNext（生产者线程）与 doOnCancel（中断线程）可能并发读写，
        //    使用线程安全的 StringBuffer
        StringBuffer fullContent = new StringBuffer();
        // 累积思考过程（[思考] 前缀 chunk），随消息持久化以便刷新后保留
        StringBuffer fullReasoning = new StringBuffer();
        // 累积已完成工具调用，随消息写入独立的 tool_call_record 表。
        List<ChatResponse.ToolCallInfo> completedToolCalls =
                Collections.synchronizedList(new ArrayList<>());
        final Long finalSessionId = sessionId;
        final ChatSession finalCreatedSession = createdSession;
        Flux<String> contentEvents = ctx.getContentFlux()
                .map(chunk -> {
                    if (log.isDebugEnabled()) {
                        log.debug("SSE emit: {}", chunk.length() > 60 ? chunk.substring(0, 60) + "..." : chunk);
                    }
                    if (chunk.startsWith(THINKING_PREFIX)) {
                        fullReasoning.append(chunk.substring(THINKING_PREFIX.length()));
                        return buildChunkEvent("reasoning", chunk.substring(THINKING_PREFIX.length()));
                    }
                    if (chunk.startsWith(ToolCallingService.EVENT_PREFIX)) {
                        // tool_call / tool_result / status 事件：JSON 已由 ToolCallingService 构造，直接透传
                        String eventJson = chunk.substring(ToolCallingService.EVENT_PREFIX.length());
                        collectCompletedToolCall(eventJson, completedToolCalls);
                        return eventJson;
                    }
                    fullContent.append(chunk);
                    return buildChunkEvent("content", chunk);
                })
                .doOnComplete(() -> persistStreamedMessage(
                        finalSessionId, fullContent.toString(), "complete",
                        fullReasoning.toString(), completedToolCalls, ctx.getTotalTokens()))
                .doOnError(error -> persistStreamedMessage(
                        finalSessionId, fullContent.toString(), "error",
                        fullReasoning.toString(), completedToolCalls, ctx.getTotalTokens()))
                .doOnCancel(() -> persistStreamedMessage(
                        finalSessionId, fullContent.toString(), "cancel",
                        fullReasoning.toString(), completedToolCalls, ctx.getTotalTokens()));

        // The client needs the id before the first LLM token so a newly
        // created conversation can appear in the sidebar immediately.
        Flux<String> eventFlux = Flux.concat(
                        Mono.just(buildSessionEvent(finalSessionId, finalCreatedSession)),
                        contentEvents)
                .concatWith(Mono.fromCallable(() -> buildCompleteEvent(
                        finalSessionId, fullContent.toString(), ctx)))
                .onErrorResume(e -> {
                    log.error("Stream error for session={}: {}", finalSessionId, e.getMessage());
                    // 错误事件中携带已累积的部分内容，方便前端兜底展示；错误详情仅进日志，不透传内部细节
                    String accumulatedContent = fullContent.toString();
                    String errorJson = buildErrorEvent(finalSessionId, "服务器处理出错，请稍后重试。", accumulatedContent);
                    return Flux.just(errorJson);
                });

        // 响应头：SSE + 禁止代理缓冲
        response.setContentType("text/event-stream;charset=UTF-8");
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("Connection", "keep-alive");
        response.setHeader("X-Accel-Buffering", "no");

        return outputStream -> {
            Writer writer = new OutputStreamWriter(outputStream, StandardCharsets.UTF_8);
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<Disposable> subscription = new AtomicReference<>();
            subscription.set(eventFlux.subscribe(
                    event -> {
                        try {
                            // 单次 write 完整事件：data:{json}\n\n，保证客户端/代理不做分帧解析
                            writer.write("data:");
                            writer.write(event);
                            writer.write("\n\n");
                            writer.flush();
                        } catch (IOException e) {
                            // 客户端断开：取消订阅，停止生产并释放连接
                            log.debug("SSE client disconnected: {}", e.getMessage());
                            Disposable d = subscription.get();
                            if (d != null && !d.isDisposed()) {
                                d.dispose();
                            }
                            latch.countDown();
                        }
                    },
                    error -> {
                        log.error("SSE stream error: {}", error.getMessage());
                        latch.countDown();
                    },
                    latch::countDown));
            try {
                latch.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                Disposable d = subscription.get();
                if (d != null && !d.isDisposed()) {
                    d.dispose();
                }
            }
        };
    }

    private String buildSessionEvent(Long sessionId, ChatSession createdSession) {
        try {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("type", "session");
            data.put("sessionId", sessionId);
            if (createdSession != null) {
                data.put("sessionName", createdSession.getSessionName());
                data.put("userId", createdSession.getUserId());
                data.put("model", createdSession.getModel());
                data.put("status", createdSession.getStatus());
            }
            return OBJECT_MAPPER.writeValueAsString(data);
        } catch (Exception e) {
            log.warn("Failed to serialize session stream event", e);
            return "{\"type\":\"session\",\"sessionId\":" + sessionId + "}";
        }
    }

    private String buildChunkEvent(String type, String content) {
        try {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("type", type);
            data.put("content", content);
            return OBJECT_MAPPER.writeValueAsString(data);
        } catch (Exception e) {
            log.warn("Failed to serialize {} stream event", type, e);
            String escapedContent = content != null
                    ? content.replace("\\", "\\\\").replace("\"", "\\\"")
                    .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")
                    : "";
            return "{\"type\":\"" + type + "\",\"content\":\"" + escapedContent + "\"}";
        }
    }

    private void persistStreamedMessage(Long sessionId, String content, String signal,
                                        String reasoning,
                                        List<ChatResponse.ToolCallInfo> completedToolCalls,
                                        long actualTokenCount) {
        List<ChatResponse.ToolCallInfo> toolCallsSnapshot = new ArrayList<>();
        if (completedToolCalls != null) {
            synchronized (completedToolCalls) {
                toolCallsSnapshot.addAll(completedToolCalls);
            }
        }
        if (content.isEmpty() && toolCallsSnapshot.isEmpty()) {
            log.warn("Stream completed with empty content: session={}, signal={}", sessionId, signal);
            return;
        }
        String metadataJson = null;
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (reasoning != null && !reasoning.isEmpty()) {
            metadata.put("reasoning", reasoning);
        }
        if (!metadata.isEmpty()) {
            try {
                metadataJson = OBJECT_MAPPER.writeValueAsString(metadata);
            } catch (Exception e) {
                log.warn("Failed to serialize streamed message metadata: session={}", sessionId);
            }
        }
        // 清理 LLM 偶发输出的 XML 工具调用文本，避免原始格式持久化到 DB
        String cleanContent = cleanXmlToolCalls(content);
        try {
            Long messageId = null;
            if (!cleanContent.isEmpty()) {
                ChatMessage savedMessage = chatService.saveMessage(
                        sessionId, "assistant", cleanContent, null,
                        (int) Math.min(actualTokenCount, Integer.MAX_VALUE), metadataJson);
                messageId = savedMessage.getId();
            }
            if (!toolCallsSnapshot.isEmpty()) {
                chatService.saveToolCallRecords(sessionId, messageId, toolCallsSnapshot);
            }
            log.info("Stream saved to DB: session={}, content length={}, tools={}, signal={}",
                    sessionId, cleanContent.length(), toolCallsSnapshot.size(), signal);
        } catch (Exception e) {
            log.error("Failed to save streamed message: session={}", sessionId, e);
        }
    }

    private void collectCompletedToolCall(String eventJson,
                                          List<ChatResponse.ToolCallInfo> completedToolCalls) {
        try {
            JsonNode event = OBJECT_MAPPER.readTree(eventJson);
            if (!"tool_result".equals(event.path("type").asText())) {
                return;
            }
            ChatResponse.ToolCallInfo.ToolCallInfoBuilder builder =
                    ChatResponse.ToolCallInfo.builder()
                            .toolName(event.path("name").asText("unknown"))
                            .success(event.path("success").asBoolean(false))
                            .durationMs(event.path("durationMs").asLong(0));
            if (event.has("round") && event.get("round").canConvertToInt()) {
                builder.round(event.get("round").intValue());
            }
            if (event.has("arguments")) {
                try {
                    builder.arguments(OBJECT_MAPPER.writeValueAsString(event.get("arguments")));
                } catch (Exception e) {
                    log.debug("Failed to serialize tool arguments: {}", e.getMessage());
                }
            }
            if (event.path("result").isTextual()) {
                builder.result(truncateToolResult(event.path("result").asText()));
            }
            if (event.has("evidenceFound") && event.get("evidenceFound").isBoolean()) {
                builder.evidenceFound(event.get("evidenceFound").booleanValue());
            }
            if (event.has("resultCount") && event.get("resultCount").canConvertToInt()) {
                builder.resultCount(event.get("resultCount").intValue());
            }
            if (event.has("relevantCount") && event.get("relevantCount").canConvertToInt()) {
                builder.relevantCount(event.get("relevantCount").intValue());
            }
            completedToolCalls.add(builder.build());
        } catch (Exception e) {
            log.debug("Failed to collect tool result event for persistence: {}", e.getMessage());
        }
    }

    private String truncateToolResult(String text) {
        if (text == null || text.length() <= 2000) {
            return text;
        }
        return text.substring(0, 2000) + "...";
    }

    /** 清理 LLM 偶发输出的 XML 工具调用文本（<invoke>...</invoke>，兼容全角竖线变体） */
    private String cleanXmlToolCalls(String text) {
        if (text == null || !text.contains("invoke")) {
            return text;
        }
        return text
                .replaceAll("[<＜][|｜]*tool_calls[>＞][\\s\\S]*?[<＜][/／][|｜]*tool_calls[>＞]", "")
                .replaceAll("[<＜][|｜]*invoke[\\s\\S]*?[<＜][/／][|｜]*invoke[>＞]", "")
                .replaceAll("(?m)^[<＜][|｜]*(?:invoke|parameter|tool_calls)[^>\\n]*>[^<\\n]*$", "")
                .replaceAll("\\n{3,}", "\\n\\n")
                .trim();
    }

    /**
     * 构建 SSE 完成事件 JSON（纯 JSON，不含 "data:" 前缀，由 Spring SSE 编码器自动添加）
     * 始终包含 content 字段，即使序列化失败也手动拼接兜底
     */
    private String buildCompleteEvent(Long sessionId, String fullContent, StreamContext ctx) {
        try {
            ObjectMapper om = new ObjectMapper();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("type", "complete");
            data.put("sessionId", sessionId);
            // 携带完整内容，方便前端直接使用
            if (fullContent != null && !fullContent.isEmpty()) {
                data.put("content", fullContent);
            }
            data.put("tokenUsage", tokenUsageMap(ctx, fullContent));
            return om.writeValueAsString(data);
        } catch (Exception e) {
            log.warn("Failed to serialize complete event, using fallback", e);
            // 兜底 JSON：始终包含 content，避免前端收到无内容的完成事件
            String escapedContent = fullContent != null
                    ? fullContent.replace("\\", "\\\\").replace("\"", "\\\"")
                    .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")
                    : "";
            return "{\"type\":\"complete\",\"sessionId\":" + sessionId
                    + ",\"content\":\"" + escapedContent + "\""
                    + ",\"tokenUsage\":{\"promptTokens\":" + ctx.getPromptTokens()
                    + ",\"completionTokens\":" + ctx.getCompletionTokens()
                    + ",\"totalTokens\":" + ctx.getTotalTokens()
                    + ",\"cachedTokens\":" + ctx.getCachedTokens()
                    + ",\"cacheWriteTokens\":" + ctx.getCacheWriteTokens() + "}}";
        }
    }

    private Map<String, Object> tokenUsageMap(StreamContext ctx, String fullContent) {
        Map<String, Object> tokenUsage = new LinkedHashMap<>();
        tokenUsage.put("promptTokens", ctx.getPromptTokens());
        tokenUsage.put("completionTokens", ctx.getCompletionTokens());
        tokenUsage.put("totalTokens", ctx.getTotalTokens());
        tokenUsage.put("cachedTokens", ctx.getCachedTokens());
        tokenUsage.put("cacheWriteTokens", ctx.getCacheWriteTokens());
        return tokenUsage;
    }

    /**
     * 构建 SSE 错误事件 JSON（纯 JSON，不含 "data:" 前缀，由 Spring SSE 编码器自动添加）
     * 携带已累积的部分内容，方便前端在流式中断时仍可展示部分结果
     */
    private String buildErrorEvent(Long sessionId, String errorMessage, String accumulatedContent) {
        try {
            ObjectMapper om = new ObjectMapper();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("type", "error");
            data.put("sessionId", sessionId);
            if (errorMessage != null) {
                data.put("error", errorMessage);
            }
            if (accumulatedContent != null && !accumulatedContent.isEmpty()) {
                data.put("content", accumulatedContent);
            }
            return om.writeValueAsString(data);
        } catch (Exception e) {
            // 极端情况：手动构造 JSON
            String escapedContent = accumulatedContent != null
                    ? accumulatedContent.replace("\\", "\\\\").replace("\"", "\\\"")
                    .replace("\n", "\\n").replace("\r", "\\r")
                    : "";
            return "{\"type\":\"error\",\"sessionId\":" + sessionId
                    + ",\"content\":\"" + escapedContent + "\"}";
        }
    }

    /**
     * 获取会话列表
     */
    @GetMapping("/sessions")
    public ApiResponse<List<ChatSession>> getSessions(
            @RequestParam(defaultValue = "default") String userId) {
        List<ChatSession> sessions = chatService.getSessions(AuthenticationContext.currentUserIdOr(userId));
        return ApiResponse.success(sessions);
    }

    /**
     * 创建新会话
     */
    @PostMapping("/sessions")
    public ApiResponse<ChatSession> createSession(@RequestBody Map<String, String> body) {
        String userId = AuthenticationContext.currentUserIdOr(body.get("userId"));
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
        assertSessionOwner(sessionId, AuthenticationContext.currentUserIdOr("default"));
        List<ChatMessage> messages = chatService.getSessionMessages(sessionId, limit);
        return ApiResponse.success(messages);
    }

    /**
     * 删除会话
     */
    @DeleteMapping("/sessions/{sessionId}")
    public ApiResponse<Void> deleteSession(@PathVariable Long sessionId) {
        assertSessionOwner(sessionId, AuthenticationContext.currentUserIdOr("default"));
        chatService.deleteSession(sessionId);
        return ApiResponse.success();
    }

    private void assertSessionOwner(Long sessionId, String userId) {
        if (!chatService.isSessionOwnedBy(sessionId, userId)) {
            // Do not reveal whether another user's session exists.
            throw new BusinessException(404, "会话不存在");
        }
    }
}
