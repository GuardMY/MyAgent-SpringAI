package com.myagent.service;

import com.myagent.config.ToolCallingConfig;
import com.myagent.core.context.ContextManager;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import com.myagent.core.llm.impl.OpenAiLlmClient;
import com.myagent.core.memory.MemoryManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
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

    private static final String THINKING_PREFIX = OpenAiLlmClient.THINKING_PREFIX;

    private final LlmClientFactory llmClientFactory;
    private final MemoryManager memoryManager;
    private final ContextManager contextManager;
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
            6. 工具调用成功仅代表请求完成。对于实时事实，只能依据工具结果中直接支持该事实的内容作答；
               如果检索结果证据不足，应如实说明无法验证，不能以训练截止日期或旧知识推断事件尚未发生
            """;

    /**
     * 处理对话请求 (流式) — v0.4 混合编排
     *
     * 简单对话 -> 直接 LLM 同步调用（经 Flux 下发）
     * 工具调用 -> 路由与工具决策同步执行，最终回答同样走同步调用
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
            // ─── 简单对话：直接调用 LLM（同步，经 Flux 下发）──────────────────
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

            // 累积完整响应，结束后写入记忆
            StringBuilder streamContent = new StringBuilder();
            // The provider clients use blocking RestClient internally. Keep
            // that work off the servlet/reactive request thread.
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
            log.info("Calling LLM sync for session={}", sessionId);
        } else {
            // ─── 工具调用模式：混合编排 (v0.4) ─────────────────────
            // 路由、工具决策与最终回答均使用同步调用，保证完整解析 tool_calls/JSON；
            // 工具执行前后推送结构化事件，最终回答经 Flux 下发。
            log.info("Tool-calling mode in stream: hybrid orchestration (sync rounds, flux answer)");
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

    /**
     * 判断文本块是否可作为正文持久化到记忆
     * 排除：推理内容、工具事件
     */
    private boolean isPersistableContent(String chunk) {
        if (chunk == null || chunk.isEmpty()) return false;
        if (chunk.startsWith(THINKING_PREFIX)) return false;
        if (chunk.startsWith(ToolCallingService.EVENT_PREFIX)) return false;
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
            // 仅返回缓存状态；健康检查由前端首次加载时显式触发。
            info.put("healthy", client.getCachedHealthStatus());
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
