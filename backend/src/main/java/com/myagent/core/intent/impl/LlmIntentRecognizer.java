package com.myagent.core.intent.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.config.IntentConfig;
import com.myagent.core.intent.IntentRecognizer;
import com.myagent.core.intent.IntentResult;
import com.myagent.core.intent.IntentType;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * LLM语义意图识别器 — 兜底方案
 * 对规则无法匹配的复杂/模糊语义调用LLM进行意图识别
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LlmIntentRecognizer implements IntentRecognizer {

    private final LlmClientFactory llmClientFactory;
    private final IntentConfig intentConfig;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 意图缓存 */
    private final Map<String, IntentResult> intentCache = new ConcurrentHashMap<>();

    private static final String INTENT_PROMPT = """
            你是一个意图识别助手。请分析用户的输入，判断其意图类型。

            可供选择的意图类型：
            1. CHAT - 日常闲聊、问候、无关紧要的对话
            2. KNOWLEDGE_QUERY - 询问知识、概念、方法、解释说明类问题
            3. TASK_PLAN - 需要多步骤分析、比较、总结、规划的复杂任务
            4. TOOL_CALL - 需要调用外部工具的请求（计算、搜索、翻译等）
            5. RAG_SEARCH - 需要检索文档知识库的问题

            请严格按以下JSON格式输出，不要输出其他内容：
            {
              "intentType": "CHAT|KNOWLEDGE_QUERY|TASK_PLAN|TOOL_CALL|RAG_SEARCH",
              "confidence": 0.0-1.0,
              "reason": "简短说明判断理由"
            }

            用户输入：%s
            """;

    @Override
    public IntentResult recognize(String userInput, String context) {
        // 检查缓存
        if (intentConfig.isCacheEnabled()) {
            String cacheKey = buildCacheKey(userInput);
            IntentResult cached = intentCache.get(cacheKey);
            if (cached != null) {
                log.debug("Intent cache hit: {}", cacheKey);
                return cached;
            }
        }

        String prompt = String.format(INTENT_PROMPT, userInput);
        if (context != null && !context.isBlank()) {
            prompt += "\n对话上下文（辅助判断）：\n" + context;
        }

        try {
            BaseLlmClient client = llmClientFactory.getDefaultClient();
            LlmParam param = LlmParam.builder()
                    .systemPrompt("你是一个精确的意图识别助手。只输出JSON，不要有其他内容。")
                    .messages(List.of(Map.of("role", "user", "content", prompt)))
                    .temperature(0.1) // 低温度保证结果稳定
                    .maxTokens(200)
                    .build();

            LlmResponse response = client.chatSync(param);
            if (!response.isSuccess()) {
                log.warn("LLM intent recognition failed: {}", response.getErrorMessage());
                return IntentResult.defaultChat(userInput);
            }

            IntentResult result = parseResponse(response.getContent(), userInput);

            // 缓存结果
            if (intentConfig.isCacheEnabled()) {
                String cacheKey = buildCacheKey(userInput);
                intentCache.put(cacheKey, result);
            }

            return result;
        } catch (Exception e) {
            log.error("LLM intent recognition error", e);
            return IntentResult.defaultChat(userInput);
        }
    }

    @Override
    public String getName() {
        return "LlmIntentRecognizer";
    }

    @Override
    public int getPriority() {
        return 5; // 低优先级，兜底使用
    }

    @SuppressWarnings("unchecked")
    private IntentResult parseResponse(String llmOutput, String originalInput) {
        try {
            // 清理LLM输出 (去除可能的markdown代码块标记)
            String json = llmOutput.trim();
            if (json.startsWith("```")) {
                json = json.substring(json.indexOf("{"));
                json = json.substring(0, json.lastIndexOf("}") + 1);
            }

            Map<String, Object> parsed = objectMapper.readValue(json, Map.class);
            String intentTypeStr = (String) parsed.get("intentType");
            double confidence = parsed.get("confidence") instanceof Number
                    ? ((Number) parsed.get("confidence")).doubleValue() : 0.5;

            IntentType intentType;
            try {
                intentType = IntentType.valueOf(intentTypeStr.toUpperCase());
            } catch (IllegalArgumentException e) {
                log.warn("Unknown intent type from LLM: {}, falling back to CHAT", intentTypeStr);
                intentType = IntentType.CHAT;
                confidence = 0.3;
            }

            return IntentResult.builder()
                    .intentType(intentType)
                    .confidence(confidence)
                    .needPlan(intentType.isNeedPlan())
                    .needTool(intentType.isNeedTool())
                    .source("llm")
                    .originalInput(originalInput)
                    .build();
        } catch (JsonProcessingException e) {
            log.warn("Failed to parse LLM intent response: {}", llmOutput);
            return IntentResult.defaultChat(originalInput);
        }
    }

    private String buildCacheKey(String userInput) {
        // 简单规范化：去空格、小写、截取前100字符
        return "intent:" + userInput.trim().toLowerCase().replaceAll("\\s+", " ")
                .substring(0, Math.min(100, userInput.length()));
    }

    /**
     * 清除意图缓存
     */
    public void clearCache() {
        intentCache.clear();
        log.info("Intent cache cleared");
    }
}
