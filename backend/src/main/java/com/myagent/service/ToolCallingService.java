package com.myagent.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import com.myagent.core.llm.LlmResponse.ToolCall;
import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import com.myagent.plugin.tool.ToolRegistry;
import lombok.Builder;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Agent 工具调用编排服务 — 对标 OpenAI Function Calling / Claude Tool Use
 *
 * 核心职责：
 * 1. 将 ToolDefinition 转换为 OpenAI function-calling 格式
 * 2. 发送 LLM 请求（携带工具列表）
 * 3. 解析 LLM 的工具调用决策
 * 4. 执行工具并反馈结果到对话上下文
 * 5. 循环直到 LLM 产出文本回复（或达到最大轮次）
 *
 * 这是 Agent 工具能力的核心编排层，使 Agent 从「聊天 Bot」
 * 升级为能执行实际任务的智能体。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ToolCallingService {

    private final ToolRegistry toolRegistry;
    private final ObjectMapper objectMapper;

    /** 工具调用最大轮次 (防止无限循环) */
    private static final int MAX_TOOL_ROUNDS = 10;

    /** 每轮 LLM 调用的最大 Token */
    private static final int PER_ROUND_MAX_TOKENS = 4096;

    /**
     * 工具调用编排结果
     */
    @Data
    @Builder
    public static class ToolCallingResult {
        /** 最终的文本回复 */
        private String finalContent;
        /** 整个过程的 Token 总消耗 */
        private long totalTokens;
        /** 工具调用记录 */
        private List<ToolCallRecord> toolCallRecords;
        /** 总耗时(ms) */
        private long durationMs;
        /** 是否成功 */
        private boolean success;
        /** 错误信息 */
        private String errorMessage;
    }

    @Data
    @Builder
    public static class ToolCallRecord {
        private int round;
        private String toolName;
        private Map<String, Object> arguments;
        private boolean success;
        private String result;
        private long durationMs;
    }

    /**
     * 执行带工具调用的对话
     *
     * @param client       LLM 客户端
     * @param systemPrompt 系统提示词
     * @param userMessage  用户消息
     * @param history      对话历史 (不含当前用户消息)
     * @return 工具调用编排结果
     */
    public ToolCallingResult executeWithTools(
            BaseLlmClient client,
            String systemPrompt,
            String userMessage,
            List<Map<String, String>> history) {
        return executeWithTools(client, client.getModelName(), systemPrompt, userMessage, history);
    }

    /** Execute tool calls with an optional model override (for model selectors from the UI). */
    public ToolCallingResult executeWithTools(
            BaseLlmClient client,
            String model,
            String systemPrompt,
            String userMessage,
            List<Map<String, String>> history) {

        long start = System.currentTimeMillis();
        List<ToolCallRecord> records = new ArrayList<>();
        long totalTokens = 0;

        // 获取所有已启用的工具定义
        List<ToolDefinition> enabledTools = toolRegistry.getAllTools();

        // 构建工具列表 (OpenAI function calling 格式)
        List<Map<String, Object>> toolDefinitions = enabledTools.stream()
                .filter(t -> toolRegistry.getExecutor(t.getName()) != null) // 只包含有执行器的
                .map(this::toOpenAiToolFormat)
                .collect(Collectors.toList());

        if (toolDefinitions.isEmpty()) {
            return ToolCallingResult.builder()
                    .finalContent("")
                    .totalTokens(0)
                    .toolCallRecords(List.of())
                    .durationMs(System.currentTimeMillis() - start)
                    .success(true)
                    .build();
        }

        log.info("ToolCallingService: {} tools available for agent use",
                toolDefinitions.size());

        // 构建消息列表 (可变的，每次迭代会追加工具结果)
        List<Map<String, String>> conversation = new ArrayList<>();
        if (history != null) {
            conversation.addAll(history);
        }
        conversation.add(Map.of("role", "user", "content", userMessage));

        // ─── 工具调用循环 (对标 OpenAI/Claude 的实现) ──────────────
        for (int round = 0; round < MAX_TOOL_ROUNDS; round++) {
            LlmParam param = LlmParam.builder()
                    .model(model != null && !model.isBlank() ? model : client.getModelName())
                    .systemPrompt(systemPrompt)
                    .messages(new ArrayList<>(conversation))
                    .tools(toolDefinitions)
                    .toolChoice("auto")
                    .temperature(0.7)
                    .maxTokens(PER_ROUND_MAX_TOKENS)
                    .build();

            LlmResponse response = client.chatSync(param);

            if (!response.isSuccess()) {
                return ToolCallingResult.builder()
                        .finalContent("抱歉，调用模型失败: " + response.getErrorMessage())
                        .totalTokens(totalTokens)
                        .toolCallRecords(records)
                        .durationMs(System.currentTimeMillis() - start)
                        .success(false)
                        .errorMessage(response.getErrorMessage())
                        .build();
            }

            // 统计 Token
            if (response.getTokenUsage() != null) {
                totalTokens += response.getTokenUsage().getTotalTokens();
            }

            // ── 如果 LLM 返回了 tool_calls ───────────────────
            if (response.hasToolCalls()) {
                log.info("ToolCallingService round {}: {} tool calls requested",
                        round + 1, response.getToolCalls().size());

                // 记录 assistant 的工具调用消息
                Map<String, String> assistantMsg = new HashMap<>();
                assistantMsg.put("role", "assistant");
                assistantMsg.put("content", response.getContent() != null ? response.getContent() : "");
                try {
                    assistantMsg.put("tool_calls", objectMapper.writeValueAsString(
                            response.getToolCalls().stream()
                                    .map(tc -> Map.of(
                                            "id", tc.getId(),
                                            "type", "function",
                                            "function", Map.of(
                                                    "name", tc.getName(),
                                                    "arguments", tc.getArguments()
                                            )
                                    ))
                                    .collect(Collectors.toList())
                    ));
                } catch (JsonProcessingException e) {
                    log.error("Failed to serialize tool_calls", e);
                }
                conversation.add(assistantMsg);

                // 执行每个工具调用
                for (ToolCall tc : response.getToolCalls()) {
                    long toolStart = System.currentTimeMillis();

                    // 解析参数
                    Map<String, Object> args;
                    try {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> parsed = objectMapper.readValue(
                                tc.getArguments(), Map.class);
                        args = parsed;
                    } catch (JsonProcessingException e) {
                        args = Map.of("raw", tc.getArguments());
                    }

                    // 通过 ToolRegistry 执行工具
                    ToolExecutor.ToolResult toolResult = toolRegistry.executeTool(
                            tc.getName(), args);

                    long toolDuration = System.currentTimeMillis() - toolStart;
                    records.add(ToolCallRecord.builder()
                            .round(round + 1)
                            .toolName(tc.getName())
                            .arguments(args)
                            .success(toolResult.success())
                            .result(toolResult.success() ? toolResult.content() : toolResult.errorMessage())
                            .durationMs(toolDuration)
                            .build());

                    // 记录 tool 结果消息
                    Map<String, String> toolMsg = new HashMap<>();
                    toolMsg.put("role", "tool");
                    toolMsg.put("tool_call_id", tc.getId());
                    toolMsg.put("name", tc.getName());
                    toolMsg.put("content", toolResult.success()
                            ? toolResult.content()
                            : "Error: " + toolResult.errorMessage());
                    conversation.add(toolMsg);

                    log.info("ToolCallingService: {} executed (success={}, duration={}ms)",
                            tc.getName(), toolResult.success(), toolDuration);
                }

                // 继续下一轮，让 LLM 处理工具结果
                continue;
            }

            // ── LLM 返回了文本回复 (无工具调用) ──────────────
            if (response.getContent() != null && !response.getContent().isBlank()) {
                return ToolCallingResult.builder()
                        .finalContent(response.getContent())
                        .totalTokens(totalTokens)
                        .toolCallRecords(records)
                        .durationMs(System.currentTimeMillis() - start)
                        .success(true)
                        .build();
            }

            // 空回复，终止循环
            break;
        }

        // 达到最大轮次仍未获得文本回复
        return ToolCallingResult.builder()
                .finalContent("已达到最大工具调用轮次 (" + MAX_TOOL_ROUNDS + ")，但未获得最终回复。"
                        + "已执行的工具: " + records.stream()
                        .map(ToolCallRecord::getToolName)
                        .collect(Collectors.joining(", ")))
                .totalTokens(totalTokens)
                .toolCallRecords(records)
                .durationMs(System.currentTimeMillis() - start)
                .success(false)
                .errorMessage("Max tool calling rounds exceeded")
                .build();
    }

    /**
     * 将 ToolDefinition 转换为 OpenAI function-calling 格式
     * 对标: https://platform.openai.com/docs/guides/function-calling
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> toOpenAiToolFormat(ToolDefinition tool) {
        Map<String, Object> function = new LinkedHashMap<>();
        function.put("name", tool.getName());
        function.put("description", tool.getDescription() != null ? tool.getDescription() : "");

        // 参数 Schema (JSON Schema 格式)
        Map<String, Object> parameters = new LinkedHashMap<>();
        if (tool.getParametersSchema() != null) {
            parameters.putAll(tool.getParametersSchema());
        } else {
            parameters.put("type", "object");
            parameters.put("properties", Map.of());
        }
        function.put("parameters", parameters);

        return Map.of(
                "type", "function",
                "function", function
        );
    }

    /**
     * 检查是否有可用的工具 (用于判断是否启用工具调用模式)
     */
    public boolean hasAvailableTools() {
        return toolRegistry.getAllTools().stream()
                .anyMatch(t -> toolRegistry.getExecutor(t.getName()) != null);
    }

    /**
     * 获取可用工具摘要 (用于日志和调试)
     */
    public String getAvailableToolsSummary() {
        return toolRegistry.getAllTools().stream()
                .filter(t -> toolRegistry.getExecutor(t.getName()) != null)
                .map(t -> String.format("%s (%s): %s",
                        t.getName(), t.getCategory(), t.getDescription()))
                .collect(Collectors.joining("\n"));
    }
}
