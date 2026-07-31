package com.myagent.service;

import com.myagent.config.ContextConfig;
import com.myagent.core.context.ContextManager;
import com.myagent.core.intent.IntentRecognizer;
import com.myagent.core.intent.IntentResult;
import com.myagent.core.intent.IntentType;
import com.myagent.core.intent.impl.LlmIntentRecognizer;
import com.myagent.core.intent.impl.RuleIntentRecognizer;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import com.myagent.core.memory.MemoryManager;
import com.myagent.core.planner.SubTask;
import com.myagent.core.planner.TaskPlan;
import com.myagent.core.planner.TaskPlanner;
import com.myagent.dao.dto.ChatResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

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
    private final RuleIntentRecognizer ruleIntentRecognizer;
    private final LlmIntentRecognizer llmIntentRecognizer;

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
        long startTime = System.currentTimeMillis();

        // 1. 意图识别
        IntentResult intent = recognizeIntent(message, null);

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

        LlmResponse llmResponse = client.chatSync(param);

        // 6. 记忆落库
        memoryManager.saveMessage(sessionId, "user", message);
        if (llmResponse.isSuccess() && llmResponse.getContent() != null) {
            memoryManager.saveMessage(sessionId, "assistant", llmResponse.getContent());
        }

        // 7. 构建响应
        long duration = System.currentTimeMillis() - startTime;
        log.info("Chat processed: session={}, intent={}, tokens={}, duration={}ms",
                sessionId, intent.getIntentType(),
                llmResponse.getTokenUsage() != null ? llmResponse.getTokenUsage().getTotalTokens() : 0,
                duration);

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
     * 意图识别 (双层机制: 规则优先 → LLM兜底)
     */
    private IntentResult recognizeIntent(String userInput, String context) {
        // 第一层: 规则匹配
        IntentResult ruleResult = ruleIntentRecognizer.recognize(userInput, context);
        if (ruleResult.getConfidence() >= 0.85) {
            log.debug("Intent resolved by rule: {}", ruleResult);
            return ruleResult;
        }

        // 第二层: LLM语义识别
        IntentResult llmResult = llmIntentRecognizer.recognize(userInput, context);
        log.debug("Intent resolved by LLM: {}", llmResult);
        return llmResult;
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
