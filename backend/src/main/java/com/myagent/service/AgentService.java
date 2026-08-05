package com.myagent.service;

import com.myagent.core.context.ContextManager;
import com.myagent.core.intent.IntentResult;
import com.myagent.core.intent.IntentService;
import com.myagent.core.intent.IntentType;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import com.myagent.core.memory.MemoryManager;
import com.myagent.core.planner.TaskPlan;
import com.myagent.core.planner.TaskPlanner;
import com.myagent.core.statistics.TokenStatisticsService;
import com.myagent.dao.dto.ChatResponse;
import com.myagent.dao.entity.ChatMessage;
import com.myagent.service.ToolCallingService.ToolCallingResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Agent核心编排服务 — 完整调用链路
 *
 * v0.2.0 新增：工具调用集成 (Tool Calling)
 * 链路：接收请求 → 意图识别 → 加载记忆+上下文 → 任务规划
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

    private final LlmClientFactory llmClientFactory;
    private final MemoryManager memoryManager;
    private final ContextManager contextManager;
    private final TaskPlanner taskPlanner;
    private final IntentService intentService;
    private final TokenStatisticsService tokenStatistics;
    private final ToolCallingService toolCallingService;
    private final ChatService chatService;

    private static final String DEFAULT_SYSTEM_PROMPT = """
            你是一个智能助手，可以回答问题、提供建议、帮助用户完成任务。
            回答要求：
            1. 准确、简洁、有帮助
            2. 如果不确定，请诚实告知
            3. 使用与用户相同的语言回复
            4. 当需要获取最新信息、执行计算或调用外部服务时，优先使用工具，不要编造答案
            """;

    /**
     * 处理对话请求 (同步) — v0.2 集成工具调用
     */
    public ChatResponse processChat(String sessionId, String userId,
                                     String message, String model) {
        Instant startTime = Instant.now();

        // 1. 意图识别
        IntentResult intent = intentService.recognize(message, null);

        // 2. 加载记忆
        List<ContextManager.ContextMessage> history = loadHistory(sessionId, message);

        // 3. 构建上下文
        BaseLlmClient client = resolveClient(model);
        String effectiveModel = resolveModel(model, client);
        ContextManager.ContextResult contextResult = contextManager.buildContext(
                DEFAULT_SYSTEM_PROMPT, sessionId, userId, history, message, effectiveModel);

        // 4. 任务规划 (如果需要)
        TaskPlan taskPlan = null;
        if (intent.isNeedPlan()) {
            taskPlan = taskPlanner.createPlan(message, null, intent);
            log.info("Task plan created: complexity={}, subtasks={}",
                    taskPlan.getComplexity(), taskPlan.getSubTasks().size());
        }

        // 5. LLM 调用 — 工具调用模式 vs 普通对话模式
        // 判断是否启用工具调用
        boolean useTools = shouldUseTools(intent);
        String content;
        long totalTokens = 0;
        List<ChatResponse.ToolCallInfo> toolCallInfos = new ArrayList<>();

        if (useTools && toolCallingService.hasAvailableTools()) {
            // ─── 工具调用模式 ───────────────────────────────────
            log.info("Agent entering tool-calling mode: intent={}, availableTools={}",
                    intent.getIntentType(), toolCallingService.hasAvailableTools());

            // 将上下文中已有消息转为对话历史
            List<Map<String, String>> chatHistory = contextResult.getMessages().stream()
                    .map(m -> Map.of("role", m.getRole(), "content", (String) m.getContent()))
                    .collect(Collectors.toList());

            // 执行工具调用编排
            ToolCallingResult toolResult = toolCallingService.executeWithTools(
                    client, effectiveModel, DEFAULT_SYSTEM_PROMPT, message, chatHistory);

            content = toolResult.getFinalContent();
            totalTokens = toolResult.getTotalTokens();

            // 记录工具调用详情
            if (toolResult.getToolCallRecords() != null) {
                for (ToolCallingService.ToolCallRecord record : toolResult.getToolCallRecords()) {
                    toolCallInfos.add(ChatResponse.ToolCallInfo.builder()
                            .toolName(record.getToolName())
                            .arguments(record.getArguments() != null
                                    ? record.getArguments().toString() : "{}")
                            .success(record.isSuccess())
                            .durationMs(record.getDurationMs())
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
            List<Map<String, String>> messages = contextResult.getMessages().stream()
                    .map(m -> Map.of("role", m.getRole(), "content", (String) m.getContent()))
                    .collect(Collectors.toList());

            LlmParam param = LlmParam.builder()
                    .model(effectiveModel)
                    .systemPrompt(DEFAULT_SYSTEM_PROMPT)
                    .messages(messages)
                    .temperature(0.7)
                    .maxTokens(4096)
                    .build();

            LlmResponse llmResponse = callLlmWithRetry(client, param, 0);
            content = llmResponse.isSuccess() ? llmResponse.getContent()
                    : "抱歉，处理请求时出现错误: " + llmResponse.getErrorMessage();

            if (llmResponse.getTokenUsage() != null) {
                totalTokens = llmResponse.getTokenUsage().getTotalTokens();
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
        tokenStatistics.record(provider, modelName, totalTokens, content != null, duration);

        log.info("Chat processed: session={}, intent={}, toolsUsed={}, tokens={}, duration={}ms",
                sessionId, intent.getIntentType(), toolCallInfos.size(), totalTokens, duration);

        ChatResponse.TokenUsageInfo tokenInfo = ChatResponse.TokenUsageInfo.builder()
                .totalTokens(totalTokens)
                .build();

        return ChatResponse.builder()
                .sessionId(sessionId != null ? Long.parseLong(sessionId.replaceAll("[^0-9]", "0")) : 0L)
                .content(content)
                .intentType(intent.getIntentType().name())
                .intentConfidence(intent.getConfidence())
                .tokenUsage(tokenInfo)
                .taskPlan(taskPlan)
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
        // 1. 意图识别 (快速，无 LLM 调用)
        IntentResult intent = intentService.recognize(message, null);

        // 2. 加载记忆
        List<ContextManager.ContextMessage> history = loadHistory(sessionId, message);

        // 3. 构建上下文
        BaseLlmClient client = resolveClient(model);
        String effectiveModel = resolveModel(model, client);
        ContextManager.ContextResult contextResult = contextManager.buildContext(
                DEFAULT_SYSTEM_PROMPT, sessionId, userId, history, message, effectiveModel);

        // 4. 任务规划 (如果需要)
        TaskPlan taskPlan = null;
        if (intent.isNeedPlan()) {
            taskPlan = taskPlanner.createPlan(message, null, intent);
            log.info("Stream mode: task plan created, complexity={}", taskPlan.getComplexity());
        }

        // 5. 判断是否需要工具调用
        boolean useTools = shouldUseTools(intent) && toolCallingService.hasAvailableTools();
        log.info("Stream mode: intent={}, useTools={}, model={}",
                intent.getIntentType(), useTools, effectiveModel);

        Flux<String> contentFlux;

        if (!useTools) {
            // ─── 真流式模式：直接调用 LLM 流式 API ──────────────────
            // 保存用户消息到短期记忆
            memoryManager.saveMessage(sessionId, "user", message);

            List<Map<String, String>> messages = contextResult.getMessages().stream()
                    .map(m -> Map.of("role", m.getRole(), "content", (String) m.getContent()))
                    .collect(Collectors.toList());

            LlmParam param = LlmParam.builder()
                    .model(effectiveModel)
                    .systemPrompt(DEFAULT_SYSTEM_PROMPT)
                    .messages(messages)
                    .temperature(0.7)
                    .maxTokens(4096)
                    .build();

            // 累积完整响应，流式结束后写入记忆
            StringBuilder streamContent = new StringBuilder();
            // The provider clients use blocking RestClient + BufferedReader
            // internally.  Keep that work off the servlet/reactive request
            // thread so each emitted token can be flushed as it arrives.
            contentFlux = client.chatStream(param)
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
                        }
                    });
            log.info("Using true LLM streaming for session={}", sessionId);
        } else {
            // ─── 工具调用模式：真流式编排 (v0.3) ──────────────────
            // 不再回退到同步 processChat()；每一轮 LLM 调用 token 级流式输出，
            // 工具执行前后推送 tool_call/status/tool_result 事件，前端全程有反馈
            log.info("Tool-calling mode in stream: true streaming orchestration");
            memoryManager.saveMessage(sessionId, "user", message);

            List<Map<String, String>> messages = contextResult.getMessages().stream()
                    .map(m -> Map.of("role", m.getRole(), "content", (String) m.getContent()))
                    .collect(Collectors.toList());

            // 累积完整响应（仅正文），流式结束后写入记忆
            StringBuilder streamContent = new StringBuilder();
            contentFlux = toolCallingService.executeWithToolsStream(
                            client, effectiveModel, DEFAULT_SYSTEM_PROMPT, message, messages)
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

        return new StreamContext(
                contentFlux,
                intent.getIntentType().name(),
                intent.getConfidence(),
                taskPlan,
                effectiveModel
        );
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

    /**
     * 判断是否启用工具调用模式
     *
     * 说明：不依赖 intent.isNeedTool()（LLM/规则识别器对"闲聊/知识"类问题的
     * needTool 默认 false，会导致实时信息类问题无法触发 web_search 等工具），
     * 而是按意图类型白名单放行——工具是否真的被调用由 LLM 在工具编排中自行决定，
     * 未触发工具时退化为普通对话，无副作用。
     */
    private boolean shouldUseTools(IntentResult intent) {
        if (intent == null) return false;
        return switch (intent.getIntentType()) {
            case TOOL_CALL, RAG_SEARCH, KNOWLEDGE_QUERY, CHAT, TASK_PLAN -> true;
            default -> false;
        };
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
    private LlmResponse callLlmWithRetry(BaseLlmClient client, LlmParam param, int attempt) {
        int maxRetries = 3;
        long baseDelayMs = 1000;

        try {
            LlmResponse response = client.chatSync(param);
            if (response.isSuccess()) {
                return response;
            }
            if (attempt < maxRetries && isRetryable(response)) {
                long delay = baseDelayMs * (long) Math.pow(2, attempt);
                log.warn("LLM call failed, retrying in {}ms (attempt {}/{})", delay, attempt + 1, maxRetries);
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                return callLlmWithRetry(client, param, attempt + 1);
            }
            return response;
        } catch (Exception e) {
            if (attempt < maxRetries) {
                long delay = baseDelayMs * (long) Math.pow(2, attempt);
                log.warn("LLM call exception, retrying in {}ms (attempt {}/{}): {}",
                        delay, attempt + 1, maxRetries, e.getMessage());
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                return callLlmWithRetry(client, param, attempt + 1);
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
        List<com.myagent.core.memory.MemoryEntry> entries = memoryManager.loadMemories(
                sessionId, 100000, "default");

        if (!entries.isEmpty()) {
            return entries.stream()
                    // MemoryManager ranks entries by weight for retrieval.  A
                    // chat transcript must be sent to the model chronologically.
                    .sorted(Comparator.comparing(
                            com.myagent.core.memory.MemoryEntry::getCreateTime,
                            Comparator.nullsLast(Comparator.naturalOrder())))
                    .map(e -> ContextManager.ContextMessage.builder()
                            .role(e.getRole())
                            .content(e.getContent())
                            .priority(50)
                            .source("history")
                            .build())
                    .collect(Collectors.toList());
        }

        // Memory is intentionally ephemeral (JVM/Redis TTL).  Restore the
        // durable conversation after a restart so later turns still have
        // context.  ChatController persists the current user message before
        // invoking the agent, therefore remove only the newest matching user
        // row from this fallback before ContextManager adds currentMessage.
        Long numericSessionId;
        try {
            numericSessionId = Long.valueOf(sessionId);
        } catch (Exception ignored) {
            return List.of();
        }

        List<ChatMessage> persisted = new ArrayList<>(
                chatService.getSessionMessages(numericSessionId, 100000));
        if (persisted.isEmpty()) {
            return List.of();
        }

        int lastIndex = persisted.size() - 1;
        ChatMessage latest = persisted.get(lastIndex);
        if ("user".equals(latest.getRole())
                && Objects.equals(latest.getContent(), currentMessage)) {
            persisted.remove(lastIndex);
        }

        return persisted.stream()
                .map(m -> ContextManager.ContextMessage.builder()
                        .role(m.getRole())
                        .content(m.getContent())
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
