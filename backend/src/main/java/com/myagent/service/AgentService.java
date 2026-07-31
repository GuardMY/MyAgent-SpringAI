package com.myagent.service;

import com.myagent.core.context.ContextManager;
import com.myagent.core.intent.IntentResult;
import com.myagent.core.intent.IntentService;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import com.myagent.core.memory.MemoryManager;
import com.myagent.core.planner.TaskPlan;
import com.myagent.core.planner.TaskPlanner;
import com.myagent.core.statistics.TokenStatisticsService;
import com.myagent.dao.dto.ChatResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Agent核心编排服务
 *
 * 完整调用链路:
 * 接收请求 → 意图识别 → 加载记忆+构建上下文 → 任务规划 → LLM调用 → 记忆落库 → 返回结果
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentService {

    private final LlmClientFactory llmClientFactory;
    private final MemoryManager memoryManager;
    private final ContextManager contextManager;
    private final TaskPlanner taskPlanner;
    private final IntentService intentService;
    private final TokenStatisticsService tokenStatistics;

    private static final String DEFAULT_SYSTEM_PROMPT = """
            你是一个智能助手，可以回答问题、提供建议、帮助用户完成任务。
            回答要求：
            1. 准确、简洁、有帮助
            2. 如果不确定，请诚实告知
            3. 使用与用户相同的语言回复
            """;

    /**
     * 处理对话请求 (同步)
     */
    public ChatResponse processChat(String sessionId, String userId,
                                     String message, String model) {
        Instant startTime = Instant.now();

        // 1. 意图识别
        IntentResult intent = intentService.recognize(message, null);

        // 2. 加载记忆
        List<ContextManager.ContextMessage> history = loadHistory(sessionId);

        // 3. 构建上下文
        String effectiveModel = model != null ? model : llmClientFactory.getDefaultClient().getModelName();
        ContextManager.ContextResult contextResult = contextManager.buildContext(
                DEFAULT_SYSTEM_PROMPT, sessionId, userId, history, message, effectiveModel);

        // 4. 任务规划 (如果需要)
        TaskPlan taskPlan = null;
        if (intent.isNeedPlan()) {
            taskPlan = taskPlanner.createPlan(message, null, intent);
            log.info("Task plan created: complexity={}, subtasks={}",
                    taskPlan.getComplexity(), taskPlan.getSubTasks().size());
        }

        // 5. LLM调用
        BaseLlmClient client = llmClientFactory.getDefaultClient();

        List<Map<String, String>> messages = contextResult.getMessages().stream()
                .map(m -> Map.of("role", m.getRole(), "content", m.getContent()))
                .collect(Collectors.toList());

        LlmParam param = LlmParam.builder()
                .model(effectiveModel)
                .systemPrompt(DEFAULT_SYSTEM_PROMPT)
                .messages(messages)
                .temperature(0.7)
                .maxTokens(4096)
                .build();

        // Retry logic
        LlmResponse llmResponse = callLlmWithRetry(client, param, 0);

        // 6. 记忆落库
        memoryManager.saveMessage(sessionId, "user", message);
        if (llmResponse.isSuccess() && llmResponse.getContent() != null) {
            memoryManager.saveMessage(sessionId, "assistant", llmResponse.getContent());
        }

        // 7. 统计Token消耗
        long duration = Duration.between(startTime, Instant.now()).toMillis();
        String provider = client.getProviderName();
        String modelName = client.getModelName();
        long totalTokens = llmResponse.getTokenUsage() != null ? llmResponse.getTokenUsage().getTotalTokens() : 0;
        tokenStatistics.record(provider, modelName, totalTokens, llmResponse.isSuccess(), duration);

        log.info("Chat processed: session={}, intent={}, tokens={}, duration={}ms",
                sessionId, intent.getIntentType(), totalTokens, duration);

        ChatResponse.TokenUsageInfo tokenInfo = llmResponse.getTokenUsage() != null
                ? ChatResponse.TokenUsageInfo.builder()
                    .promptTokens(llmResponse.getTokenUsage().getPromptTokens())
                    .completionTokens(llmResponse.getTokenUsage().getCompletionTokens())
                    .totalTokens(llmResponse.getTokenUsage().getTotalTokens())
                    .build()
                : ChatResponse.TokenUsageInfo.builder().build();

        return ChatResponse.builder()
                .sessionId(Long.parseLong(sessionId.replaceAll("[^0-9]", "0")))
                .content(llmResponse.isSuccess() ? llmResponse.getContent() : "抱歉，处理请求时出现错误: " + llmResponse.getErrorMessage())
                .intentType(intent.getIntentType().name())
                .intentConfidence(intent.getConfidence())
                .tokenUsage(tokenInfo)
                .taskPlan(taskPlan)
                .build();
    }

    /**
     * 处理对话请求 (流式)
     */
    public Flux<String> processChatStream(String sessionId, String userId,
                                           String message, String model) {
        // 简化流式处理：使用同步调用 + 模拟流式输出
        ChatResponse response = processChat(sessionId, userId, message, model);

        if (response.getContent() == null) {
            return Flux.just("抱歉，处理请求时出现错误。");
        }

        // 按句子拆分模拟流式输出
        String[] parts = response.getContent().split("(?<=[。！？.!?\\n])");
        return Flux.fromArray(parts).filter(s -> !s.isBlank());
    }

    /**
     * LLM调用带重试机制
     * 最多重试3次，指数退避延迟
     */
    private LlmResponse callLlmWithRetry(BaseLlmClient client, LlmParam param, int attempt) {
        int maxRetries = 3;
        long baseDelayMs = 1000;

        try {
            LlmResponse response = client.chatSync(param);
            if (response.isSuccess()) {
                return response;
            }
            // 模型返回了错误，判断是否可重试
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

    /**
     * 判断LLM错误是否可重试
     */
    private boolean isRetryable(LlmResponse response) {
        String error = response.getErrorMessage();
        if (error == null) return false;
        String lower = error.toLowerCase();
        return lower.contains("timeout") || lower.contains("rate") || lower.contains("capacity")
                || lower.contains("overload") || lower.contains("503") || lower.contains("502")
                || lower.contains("429") || lower.contains("temporary");
    }

    /**
     * 加载会话历史
     */
    private List<ContextManager.ContextMessage> loadHistory(String sessionId) {
        List<com.myagent.core.memory.MemoryEntry> entries = memoryManager.loadMemories(
                sessionId, 100000, "default");

        return entries.stream()
                .map(e -> ContextManager.ContextMessage.builder()
                        .role(e.getRole())
                        .content(e.getContent())
                        .priority(50)
                        .source("history")
                        .build())
                .collect(Collectors.toList());
    }

    /**
     * 获取Agent运行状态
     */
    public Map<String, Object> getAgentStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("status", "running");

        // LLM状态
        Map<String, Object> llmStatus = new LinkedHashMap<>();
        llmClientFactory.getAllClients().forEach((name, client) -> {
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("model", client.getModelName());
            info.put("healthy", client.healthCheck());
            llmStatus.put(name, info);
        });
        status.put("llm_providers", llmStatus);

        return status;
    }
}
