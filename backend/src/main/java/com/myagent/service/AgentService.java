package com.myagent.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.config.ToolCallingConfig;
import com.myagent.core.context.ContextManager;

import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import com.myagent.core.memory.MemoryManager;
import com.myagent.core.statistics.TokenStatisticsService;
import com.myagent.dao.dto.ChatResponse;
import com.myagent.service.ToolCallingService.ToolCallingResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Agent核心编排服务 — 完整调用链路
 *
 * v0.2.0 新增：工具调用集成 (Tool Calling)
 * 链路：接收请求 → 加载记忆+上下文 → 工具编排/普通对话
 *       → [工具调用循环 → 执行工具 → 反馈结果 → LLM再推理]  ← 新增
 *       → 记忆落库 → 返回结果
 *
 * 对标：OpenAI Function Calling / Claude Tool Use / Coze 工作流
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentService {

    private static final String THINKING_PREFIX = "[思考] ";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    /** 持久化到消息元数据的工具结果最大长度 */
    private static final int TOOL_RESULT_MAX_CHARS = 2000;

    private final LlmClientFactory llmClientFactory;
    private final MemoryManager memoryManager;
    private final ContextManager contextManager;
    private final TokenStatisticsService tokenStatistics;
    private final ToolCallingService toolCallingService;
    private final ToolCallingConfig toolCallingConfig;

    private static final String DEFAULT_SYSTEM_PROMPT = """
            你是一个智能助手，可以回答问题、提供建议、帮助用户完成任务。
            回答要求：
            1. 准确、简洁、有帮助
            2. 如果不确定，请诚实告知
            3. 使用与用户相同的语言回复
            4. 当需要获取最新信息、执行计算或调用外部服务时，优先使用工具，不要编造答案
            5. 使用工具时，一旦获得足够信息，请立即基于工具结果回答，不要反复调用工具
            6. 同一问题最多调用 2~3 次工具；如果工具结果已经覆盖所需信息，直接给出最终回答
            7. 回答正文中不要输出 <invoke>、<tool_calls>、<parameter> 等工具调用标记，工具调用由系统处理
            8. 工具调用成功仅代表请求完成。对于实时事实，只能依据工具结果中直接支持该事实的内容作答；
               如果检索结果证据不足，应如实说明无法验证，不能以训练截止日期或旧知识推断事件尚未发生
            """;

    /**
     * 处理对话请求 (同步) — v0.2 集成工具调用
     */
    public ChatResponse processChat(String sessionId, String userId,
                                     String message, String model) {
        Instant startTime = Instant.now();
        long deadline = toolCallingConfig.getRequestTimeoutMs() > 0
                ? startTime.toEpochMilli() + toolCallingConfig.getRequestTimeoutMs()
                : Long.MAX_VALUE;

        // 1. 加载记忆
        List<ContextManager.ContextMessage> history = loadHistory(sessionId, message);

        // 3. 构建上下文
        BaseLlmClient client = resolveClient(model);
        String effectiveModel = resolveModel(model, client);
        ContextManager.ContextResult contextResult = contextManager.buildContext(
                DEFAULT_SYSTEM_PROMPT, sessionId, userId, history, message, effectiveModel);

        // 4. LLM 调用 — 工具调用模式 vs 普通对话模式
        // 工具可用时直接启用（意图识别已移除，路由由 LLM 在工具编排中自主完成）
        boolean useTools = toolCallingService.hasAvailableTools();
        String content;
        long totalTokens = 0;
        long cachedTokens = 0;
        long cacheWriteTokens = 0;
        List<ChatResponse.ToolCallInfo> toolCallInfos = new ArrayList<>();

        if (useTools && toolCallingService.hasAvailableTools()) {
            // ─── 工具调用模式 ───────────────────────────────────
            log.info("Agent entering tool-calling mode: availableTools={}",
                    toolCallingService.hasAvailableTools());

            // 将上下文中已有消息转为对话历史
            List<Map<String, String>> chatHistory = toLlmMessages(contextResult, false);

            // 执行工具调用编排
            ToolCallingResult toolResult = toolCallingService.executeWithTools(
                    client, effectiveModel, DEFAULT_SYSTEM_PROMPT, message, chatHistory,
                    new ToolCallingService.ToolCallingOptions(
                            contextResult.getCacheKey(), Set.of()));

            content = toolResult.getFinalContent();
            totalTokens = toolResult.getTotalTokens();
            cachedTokens = toolResult.getCachedTokens();
            cacheWriteTokens = toolResult.getCacheWriteTokens();
            traceRagFinalAnswer(sessionId, toolCallInfos, content);

            // 记录工具调用详情
            if (toolResult.getToolCallRecords() != null) {
                for (ToolCallingService.ToolCallRecord record : toolResult.getToolCallRecords()) {
                    toolCallInfos.add(ChatResponse.ToolCallInfo.builder()
                            .round(record.getRound())
                            .toolName(record.getToolName())
                            .arguments(toolArgumentsJson(record.getArguments()))
                            .success(record.isSuccess())
                            .durationMs(record.getDurationMs())
                            .result(truncate(record.getResult(), TOOL_RESULT_MAX_CHARS))
                            .evidenceFound(metadataBoolean(record.getMetadata(), "evidenceFound"))
                            .resultCount(metadataInteger(record.getMetadata(), "resultCount"))
                            .relevantCount(metadataInteger(record.getMetadata(), "relevantCount"))
                            .build());
                    log.info("Tool call: {} (success={}, {}ms)",
                            record.getToolName(), record.isSuccess(), record.getDurationMs());
                }
            }

            if (!toolResult.isSuccess() && content == null) {
                content = "抱歉，工具调用过程出现问题: " +
                        (toolResult.getErrorMessage() != null ? toolResult.getErrorMessage() : "未知错误");
            }

        } else {
            // ─── 普通对话模式 (无工具) ──────────────────────────
            List<Map<String, String>> messages = toLlmMessages(contextResult, true);

            LlmParam param = LlmParam.builder()
                    .model(effectiveModel)
                    .systemPrompt(DEFAULT_SYSTEM_PROMPT)
                    .messages(messages)
                    .temperature(0.7)
                    .maxTokens(4096)
                    .cacheKey(contextResult.getCacheKey())
                    .cacheSystemBreakpoint(true)
                    .build();

            LlmResponse llmResponse = callLlmWithRetry(client, param, 0, deadline);
            if (!llmResponse.isSuccess()) {
                log.warn("AgentService: model call failed: {}", llmResponse.getErrorMessage());
            }
            content = llmResponse.isSuccess() ? llmResponse.getContent()
                    : "抱歉，模型服务暂时不可用，请稍后重试。";

            if (llmResponse.getTokenUsage() != null) {
                totalTokens = llmResponse.getTokenUsage().getTotalTokens();
                cachedTokens = llmResponse.getTokenUsage().getCachedTokens();
                cacheWriteTokens = llmResponse.getTokenUsage().getCacheWriteTokens();
            }
        }

        // 6. 记忆落库
        memoryManager.saveMessage(sessionId, "user", message);
        if (content != null) {
            memoryManager.saveMessage(sessionId, "assistant", content);
        }

        // 7. 统计Token消耗
        long duration = Duration.between(startTime, Instant.now()).toMillis();
        String provider = client.getProviderName();
        String modelName = client.getModelName();
        tokenStatistics.record(provider, modelName, totalTokens, content != null, duration, cachedTokens);

        log.info("Chat processed: session={}, toolsUsed={}, tokens={}, duration={}ms",
                sessionId, toolCallInfos.size(), totalTokens, duration);

        ChatResponse.TokenUsageInfo tokenInfo = ChatResponse.TokenUsageInfo.builder()
                .totalTokens(totalTokens)
                .cachedTokens(cachedTokens)
                .cacheWriteTokens(cacheWriteTokens)
                .build();

        return ChatResponse.builder()
                .sessionId(sessionId != null ? Long.parseLong(sessionId.replaceAll("[^0-9]", "0")) : 0L)
                .content(content)
                .tokenUsage(tokenInfo)
                .toolCalls(toolCallInfos.isEmpty() ? null : toolCallInfos)
                .build();
    }

    /**
     * 处理对话请求 (流式) — v0.2 真流式重构
     *
     * 简单对话 -> 直接 LLM token 级流式输出
     * 需要工具调用 -> 退回同步编排 + 按句拆分模拟流式
     *
     * @return StreamContext 包含内容流与元数据
     */
    public StreamContext processChatStream(String sessionId, String userId,
                                           String message, String model) {
        // 1. 加载记忆
        List<ContextManager.ContextMessage> history = loadHistory(sessionId, message);

        // 3. 构建上下文
        BaseLlmClient client = resolveClient(model);
        String effectiveModel = resolveModel(model, client);
        ContextManager.ContextResult contextResult = contextManager.buildContext(
                DEFAULT_SYSTEM_PROMPT, sessionId, userId, history, message, effectiveModel);

        // 4. 判断是否需要工具调用（工具可用时直接启用，路由由 LLM 自主完成）
        boolean useTools = toolCallingService.hasAvailableTools();
        log.info("Stream mode: useTools={}, model={}", useTools, effectiveModel);

        Flux<String> contentFlux;
        AtomicLong promptTokens = new AtomicLong();
        AtomicLong completionTokens = new AtomicLong();
        AtomicLong totalTokens = new AtomicLong();
        AtomicLong cachedTokens = new AtomicLong();
        AtomicLong cacheWriteTokens = new AtomicLong();
        Consumer<LlmResponse.TokenUsage> usageSink = usage -> {
            promptTokens.addAndGet(usage.getPromptTokens());
            completionTokens.addAndGet(usage.getCompletionTokens());
            totalTokens.addAndGet(usage.getTotalTokens());
            cachedTokens.addAndGet(usage.getCachedTokens());
            cacheWriteTokens.addAndGet(usage.getCacheWriteTokens());
        };

        if (!useTools) {
            // ─── 真流式模式：直接调用 LLM 流式 API ──────────────────
            // 保存用户消息到短期记忆
            memoryManager.saveMessage(sessionId, "user", message);

            List<Map<String, String>> messages = toLlmMessages(contextResult, true);

            LlmParam param = LlmParam.builder()
                    .model(effectiveModel)
                    .systemPrompt(DEFAULT_SYSTEM_PROMPT)
                    .messages(messages)
                    .temperature(0.7)
                    .maxTokens(4096)
                    .cacheKey(contextResult.getCacheKey())
                    .cacheSystemBreakpoint(true)
                    .build();

            // 累积完整响应，流式结束后写入记忆
            StringBuilder streamContent = new StringBuilder();
            // The provider clients use blocking RestClient + BufferedReader
            // internally.  Keep that work off the servlet/reactive request
            // thread so each emitted token can be flushed as it arrives.
            contentFlux = client.chatStream(param, usageSink)
                    .subscribeOn(Schedulers.boundedElastic())
                    // The OpenAI-compatible client prefixes reasoning chunks
                    // for transport. Keep those out of memory/context history.
                    .doOnNext(chunk -> {
                        if (!chunk.startsWith(THINKING_PREFIX)) {
                            streamContent.append(chunk);
                        }
                    })
                    .doOnComplete(() -> {
                        String full = streamContent.toString();
                        if (!full.isEmpty()) {
                            memoryManager.saveMessage(sessionId, "assistant", full);
                            log.debug("Memory saved for session={}, length={}", sessionId, full.length());
                            // 工具模式流式回答同样埋点最终答案，便于 RAG badcase 复盘
                            log.info("RAG_ANSWER_TRACE session={} streamToolMode=true content={}",
                                    sessionId, full);
                        }
                    });
            log.info("Using true LLM streaming for session={}", sessionId);
        } else {
            // ─── 工具调用模式：真流式编排 (v0.3) ──────────────────
            // 不再回退到同步 processChat()；每一轮 LLM 调用 token 级流式输出，
            // 工具执行前后推送 tool_call/status/tool_result 事件，前端全程有反馈
            log.info("Tool-calling mode in stream: true streaming orchestration");
            memoryManager.saveMessage(sessionId, "user", message);

            List<Map<String, String>> messages = toLlmMessages(contextResult, false);

            // 累积完整响应（仅正文），流式结束后写入记忆
            StringBuilder streamContent = new StringBuilder();
            contentFlux = toolCallingService.executeWithToolsStream(
                            client, effectiveModel, DEFAULT_SYSTEM_PROMPT, message, messages,
                            new ToolCallingService.ToolCallingOptions(
                                    contextResult.getCacheKey(), Set.of()),
                            usageSink)
                    .subscribeOn(Schedulers.boundedElastic())
                    .doOnNext(chunk -> {
                        if (isPersistableContent(chunk)) {
                            streamContent.append(chunk);
                        }
                    })
                    .doOnComplete(() -> {
                        String full = streamContent.toString();
                        if (!full.isEmpty()) {
                            memoryManager.saveMessage(sessionId, "assistant", full);
                            log.debug("Memory saved for session={}, length={}", sessionId, full.length());
                        }
                    });
        }

        if (toolCallingConfig.getRequestTimeoutMs() > 0) {
            contentFlux = contentFlux.timeout(
                    Duration.ofMillis(toolCallingConfig.getRequestTimeoutMs()),
                    Flux.just("抱歉，请求处理超时，请稍后重试或简化问题。"));
        }

        return new StreamContext(contentFlux, effectiveModel, promptTokens, completionTokens,
                totalTokens, cachedTokens, cacheWriteTokens);
    }

    /**
     * ContextManager already places the base system prompt and latest user message in its result.
     * LlmParam adds the base prompt separately, while ToolCallingService adds the latest message,
     * so strip those two entries selectively to avoid duplicate instructions and duplicate questions.
     */
    private List<Map<String, String>> toLlmMessages(ContextManager.ContextResult contextResult,
                                                    boolean includeLatestMessage) {
        return contextResult.getMessages().stream()
                .filter(message -> !"system_prompt".equals(message.getSource()))
                .filter(message -> includeLatestMessage || !"latest".equals(message.getSource()))
                .map(message -> {
                    Map<String, String> mapped = new LinkedHashMap<>();
                    mapped.put("role", message.getRole());
                    mapped.put("content", message.getContent() == null ? "" : message.getContent());
                    if (message.isCacheBreakpoint()) {
                        mapped.put("cache_breakpoint", "true");
                    }
                    return mapped;
                })
                .collect(Collectors.toList());
    }

    private Boolean metadataBoolean(Map<String, Object> metadata, String key) {
        if (metadata == null || !(metadata.get(key) instanceof Boolean value)) {
            return null;
        }
        return value;
    }

    /** 同步链路：只有当本请求确实用过 kb_search 时才记录最终答案，关联 RAG 溯源。 */
    private void traceRagFinalAnswer(String sessionId,
                                     List<ChatResponse.ToolCallInfo> toolCallInfos,
                                     String content) {
        if (content == null || content.isBlank()) {
            return;
        }
        boolean usedKbSearch = toolCallInfos != null && toolCallInfos.stream()
                .anyMatch(info -> "kb_search".equals(info.getToolName()));
        if (usedKbSearch) {
            log.info("RAG_ANSWER_TRACE session={} kbSearchUsed=true content={}",
                    sessionId, content);
        }
    }

    private Integer metadataInteger(Map<String, Object> metadata, String key) {
        if (metadata == null || !(metadata.get(key) instanceof Number value)) {
            return null;
        }
        return value.intValue();
    }

    private String toolArgumentsJson(Map<String, Object> arguments) {
        if (arguments == null || arguments.isEmpty()) {
            return "{}";
        }
        try {
            return OBJECT_MAPPER.writeValueAsString(arguments);
        } catch (JsonProcessingException e) {
            return arguments.toString();
        }
    }

    private String truncate(String text, int maxChars) {
        if (text == null) {
            return null;
        }
        return text.length() <= maxChars ? text : text.substring(0, maxChars) + "...";
    }

    /**
     * 判断文本块是否可作为正文持久化到记忆
     * 排除：推理内容、工具事件、流式工具调用决策
     */
    private boolean isPersistableContent(String chunk) {
        if (chunk == null || chunk.isEmpty()) return false;
        if (chunk.startsWith(THINKING_PREFIX)) return false;
        if (chunk.startsWith(ToolCallingService.EVENT_PREFIX)) return false;
        if (chunk.startsWith("[TOOL_CALLS]")) return false;
        return true;
    }

    /** Resolve a selector sent by the UI as either a provider id or model id. */
    private BaseLlmClient resolveClient(String requestedModel) {
        BaseLlmClient defaultClient = llmClientFactory.getDefaultClient();
        if (requestedModel == null || requestedModel.isBlank()) {
            return defaultClient;
        }
        if (requestedModel.equalsIgnoreCase(defaultClient.getProviderName())) {
            return defaultClient;
        }

        Map<String, BaseLlmClient> clients = llmClientFactory.getAllClients();
        if (clients == null || clients.isEmpty()) {
            return defaultClient;
        }
        return clients.entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(requestedModel)
                        || entry.getValue().getProviderName().equalsIgnoreCase(requestedModel))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(defaultClient);
    }

    /** Replace a provider selector with the model configured for that provider. */
    private String resolveModel(String requestedModel, BaseLlmClient client) {
        if (requestedModel == null || requestedModel.isBlank()
                || requestedModel.equalsIgnoreCase(client.getProviderName())) {
            return client.getModelName();
        }
        return requestedModel;
    }

    /**
     * LLM调用带重试机制
     */
    private LlmResponse callLlmWithRetry(BaseLlmClient client, LlmParam param, int attempt,
                                         long deadline) {
        int maxRetries = 3;
        long baseDelayMs = 1000;

        if (deadline != Long.MAX_VALUE && System.currentTimeMillis() > deadline) {
            return LlmResponse.error("请求处理超时(已停止重试)");
        }

        try {
            LlmResponse response = client.chatSync(param);
            if (response.isSuccess()) {
                return response;
            }
            if (attempt < maxRetries && isRetryable(response)) {
                long delay = baseDelayMs * (long) Math.pow(2, attempt);
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    return LlmResponse.error("请求处理超时(已停止重试)");
                }
                log.warn("LLM call failed, retrying in {}ms (attempt {}/{})", delay, attempt + 1, maxRetries);
                try {
                    Thread.sleep(Math.min(delay, Math.max(0, remaining)));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                return callLlmWithRetry(client, param, attempt + 1, deadline);
            }
            return response;
        } catch (Exception e) {
            if (attempt < maxRetries) {
                long delay = baseDelayMs * (long) Math.pow(2, attempt);
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    return LlmResponse.error("请求处理超时(已停止重试)");
                }
                log.warn("LLM call exception, retrying in {}ms (attempt {}/{}): {}",
                        delay, attempt + 1, maxRetries, e.getMessage());
                try {
                    Thread.sleep(Math.min(delay, Math.max(0, remaining)));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                return callLlmWithRetry(client, param, attempt + 1, deadline);
            }
            log.error("LLM call failed after {} retries", maxRetries, e);
            return LlmResponse.error("LLM调用失败(已重试" + maxRetries + "次): " + e.getMessage());
        }
    }

    private boolean isRetryable(LlmResponse response) {
        String error = response.getErrorMessage();
        if (error == null) return false;
        String lower = error.toLowerCase();
        return lower.contains("timeout") || lower.contains("rate") || lower.contains("capacity")
                || lower.contains("overload") || lower.contains("503") || lower.contains("502")
                || lower.contains("429") || lower.contains("temporary");
    }

    private List<ContextManager.ContextMessage> loadHistory(String sessionId, String currentMessage) {
        List<com.myagent.core.memory.MemoryEntry> entries = new ArrayList<>(
                memoryManager.loadConversationHistory(sessionId, 100000));

        // ChatController persists the current user message before invoking the agent.
        // ContextManager adds it as the latest message, so remove only that newest row.
        if (!entries.isEmpty()) {
            int lastIndex = entries.size() - 1;
            com.myagent.core.memory.MemoryEntry latest = entries.get(lastIndex);
            if ("user".equals(latest.getRole())
                    && Objects.equals(latest.getContent(), currentMessage)) {
                entries.remove(lastIndex);
            }
        }

        return entries.stream()
                .map(entry -> ContextManager.ContextMessage.builder()
                        .role(entry.getRole())
                        .content(entry.getContent())
                        .priority(50)
                        .source("history")
                        .build())
                .collect(Collectors.toList());
    }

    /**
     * 获取Agent运行状态 (含工具信息)
     */
    public Map<String, Object> getAgentStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("status", "running");

        // LLM状态
        Map<String, Object> llmStatus = new LinkedHashMap<>();
        llmClientFactory.getAllClients().forEach((name, client) -> {
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("model", client.getModelName());
            // 使用缓存状态，避免阻塞等待真实HTTP健康检查
            info.put("healthy", client.getCachedHealthStatus());
            // 触发后台异步健康检查（缓存未过期则跳过）
            client.refreshHealthAsync();
            llmStatus.put(name, info);
        });
        status.put("llm_providers", llmStatus);

        // 工具状态 (v0.2 新增)
        Map<String, Object> toolStatus = new LinkedHashMap<>();
        toolStatus.put("total_tools", toolCallingService.hasAvailableTools());
        toolStatus.put("available_tools_summary", toolCallingService.getAvailableToolsSummary());
        status.put("tools", toolStatus);

        return status;
    }
}
