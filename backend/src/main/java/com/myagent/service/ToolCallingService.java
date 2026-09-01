package com.myagent.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.common.util.TokenUtil;
import com.myagent.config.ContextConfig;
import com.myagent.config.ToolCallingConfig;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import com.myagent.core.llm.LlmResponse.ToolCall;
import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import com.myagent.plugin.tool.ToolRegistry;
import com.myagent.plugin.tool.ToolResultStore;
import lombok.Builder;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
    private final ContextConfig contextConfig;
    private final ToolCallingConfig toolCallingConfig;
    private final ToolResultStore toolResultStore;

    /** 流式事件前缀：内部传输标记，ChatController 识别后转为对应 SSE 事件类型 */
    public static final String EVENT_PREFIX = "[EVENT]";

    private static final String FINAL_ANSWER_INSTRUCTIONS = """

            现在进入最终回答阶段。必须只依据对话中的工具结果回答，尤其是实时问题：
            1. 工具“执行成功”只表示请求完成，不表示已经找到了答案；若结果标明证据不足，不得把它当成事实依据。
            2. 工具提供的当前时间和来源内容优先于模型训练截止日期或既有知识；不得以训练截止日期推断某事件尚未发生。
            3. 只有工具结果直接支持时，才能断言具体的时间、比分、冠军或“尚未发生”。没有可核实证据时，应明确说明本次检索未能验证该事实，不得编造或补全。
            4. 不要复述工具调用过程、内部标记或本段指令。
            """;

    private static final int MAX_ROUTED_TOOLS = 3;
    private static final int TOOL_SUMMARY_DESCRIPTION_MAX_CHARS = 160;
    private static final String TOOL_RESULT_LOOKUP = "tool_result_lookup";
    private static final String TOOL_ROUTER_INSTRUCTIONS = """

            你是工具路由器。根据用户当前消息，从下面的工具摘要中选择回答该问题确有必要的工具。
            普通问候、解释、写作和不需要外部数据或执行能力的问题不要选择工具。
            最多选择 3 个工具，只能使用摘要中给出的工具名。
            只输出 JSON，不要 Markdown 或其他文字：{"tools":["tool_name"]}。
            不需要工具时输出：{"tools":[]}。

            可用工具：
            """;

    /**
     * 工具编排选项：缓存键 + 排除工具（子 Agent 用排除 run_subagent 防递归）
     */
    public record ToolCallingOptions(String cacheKey, java.util.Set<String> excludedTools) {
        public static ToolCallingOptions none() {
            return new ToolCallingOptions(null, java.util.Set.of());
        }
    }

    private record ToolRouting(List<ToolDefinition> tools, LlmResponse.TokenUsage usage) {
    }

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
        /** 缓存命中的输入 token（provider 支持时累加） */
        private long cachedTokens;
        /** 写入缓存的输入 token（provider 支持时累加） */
        private long cacheWriteTokens;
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
        private Map<String, Object> metadata;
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
        return executeWithTools(client, model, systemPrompt, userMessage, history,
                ToolCallingOptions.none());
    }

    /** Execute tool calls with cache key and tool exclusion options. */
    public ToolCallingResult executeWithTools(
            BaseLlmClient client,
            String model,
            String systemPrompt,
            String userMessage,
            List<Map<String, String>> history,
            ToolCallingOptions options) {

        ToolCallingOptions opts = options == null ? ToolCallingOptions.none() : options;

        long start = System.currentTimeMillis();
        long deadline = toolCallingConfig.getRequestTimeoutMs() > 0
                ? start + toolCallingConfig.getRequestTimeoutMs() : Long.MAX_VALUE;
        List<ToolCallRecord> records = new ArrayList<>();
        Map<String, ToolExecutor.ToolResult> executedResults = new ConcurrentHashMap<>();
        long totalTokens = 0;
        long cachedTokens = 0;
        long cacheWriteTokens = 0;
        boolean budgetExceeded = false;
        boolean timedOut = false;

        // 构建消息列表 (可变的，每次迭代会追加工具结果)
        List<Map<String, String>> conversation = new ArrayList<>();
        if (history != null) {
            conversation.addAll(history);
        }
        conversation.add(Map.of("role", "user", "content", userMessage));

        ToolRouting routing = routeTools(client, model, userMessage, enabledTools(opts.excludedTools()));
        if (routing.usage() != null) {
            totalTokens += routing.usage().getTotalTokens();
            cachedTokens += routing.usage().getCachedTokens();
            cacheWriteTokens += routing.usage().getCacheWriteTokens();
        }
        List<Map<String, Object>> toolDefinitions = toOpenAiToolFormats(routing.tools());
        log.info("ToolCallingService: routed {} candidate tool(s)", toolDefinitions.size());

        if (toolDefinitions.isEmpty()) {
            return generateAnswerWithoutTools(client, model, systemPrompt, conversation, opts,
                    totalTokens, cachedTokens, cacheWriteTokens, records, start);
        }

        // ─── 工具调用循环 (对标 OpenAI/Claude 的实现) ──────────────
        int duplicateCount = 0;
        int executedTools = 0;
        for (int round = 0; round < toolCallingConfig.getMaxToolRounds(); round++) {
            if (isDeadlineExceeded(deadline)) {
                timedOut = true;
                break;
            }
            if (isTokenBudgetExceeded(totalTokens)) {
                budgetExceeded = true;
                break;
            }
            curateConversation(conversation);
            LlmParam param = LlmParam.builder()
                    .model(model != null && !model.isBlank() ? model : client.getModelName())
                    .systemPrompt(systemPrompt)
                    .messages(new ArrayList<>(conversation))
                    .tools(toolDefinitions)
                    .toolChoice("auto")
                    .temperature(0.7)
                    .maxTokens(toolCallingConfig.getPerRoundMaxTokens())
                    .cacheKey(opts.cacheKey())
                    .cacheSystemBreakpoint(true)
                    .build();

            LlmResponse response = client.chatSync(param);

            if (!response.isSuccess()) {
                log.warn("ToolCallingService: model call failed: {}", response.getErrorMessage());
                return ToolCallingResult.builder()
                        .finalContent("抱歉，模型服务暂时不可用，请稍后重试。")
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
                cachedTokens += response.getTokenUsage().getCachedTokens();
                cacheWriteTokens += response.getTokenUsage().getCacheWriteTokens();
            }
            if (isTokenBudgetExceeded(totalTokens)) {
                budgetExceeded = true;
                log.warn("ToolCallingService: total token budget {} exceeded after round {}, stopping",
                        toolCallingConfig.getMaxTotalTokens(), round + 1);
                break;
            }

            // ── 如果 LLM 返回了 tool_calls ───────────────────
            if (response.hasToolCalls()) {
                // 重复工具调用检测（与流式版一致）：相同调用序列连续出现时终止循环，
                // 让 LLM 基于已有工具结果总结回答
                if (isDuplicateToolCalls(conversation, response.getToolCalls())) {
                    duplicateCount++;
                    log.warn("ToolCallingService round {}: duplicate tool calls, count={}",
                            round + 1, duplicateCount);
                    if (duplicateCount >= toolCallingConfig.getMaxDuplicateRounds()) {
                        log.warn("ToolCallingService: duplicate tool calls exceeded limit, answering directly");
                        break;
                    }
                } else {
                    duplicateCount = 0;
                }
                log.info("ToolCallingService round {}: {} tool calls requested",
                        round + 1, response.getToolCalls().size());

                // 记录 assistant 的工具调用消息
                Map<String, String> assistantMsg = new LinkedHashMap<>();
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
                    if (isDeadlineExceeded(deadline)) {
                        timedOut = true;
                        appendToolResultMessage(conversation, tc, timeoutResult());
                        log.warn("ToolCallingService: request timeout reached, skipping tool {}", tc.getName());
                        continue;
                    }
                    if (!isToolApproved(tc)) {
                        ToolExecutor.ToolResult denied = approvalDeniedResult(tc);
                        records.add(ToolCallRecord.builder()
                                .round(round + 1)
                                .toolName(tc.getName())
                                .arguments(Map.of())
                                .success(false)
                                .result(denied.errorMessage())
                                .durationMs(0)
                                .build());
                        appendToolResultMessage(conversation, tc, denied);
                        log.warn("ToolCallingService: blocked unapproved tool {}", tc.getName());
                        continue;
                    }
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

                    String idempotencyKey = idempotencyKey(tc, args);
                    ToolExecutor.ToolResult curated = executedResults.get(idempotencyKey);
                    if (curated != null) {
                        appendToolResultMessage(conversation, tc, curated);
                        log.info("ToolCallingService: reused result for duplicate tool call {} ({})",
                                tc.getName(), idempotencyKey);
                        continue;
                    }

                    if (executedTools >= toolCallingConfig.getMaxToolExecutions()) {
                        // Preserve the assistant/tool protocol pairing for the final LLM request,
                        // but do not expose an unexecuted call as a user-visible tool invocation.
                        appendToolResultMessage(conversation, tc, toolBudgetExceededResult());
                        log.info("ToolCallingService: skipped {} because the execution budget is exhausted",
                                tc.getName());
                        continue;
                    }
                    // 工具轮次与单轮并行调用是两个不同维度。这里额外限制实际执行数，
                    // 防止模型通过改写查询或一次返回多个调用绕过预算。
                    ToolExecutor.ToolResult toolResult = toolRegistry.executeTool(tc.getName(), args);
                    curated = curateToolResult(toolResult);
                    executedResults.put(idempotencyKey, curated);
                    executedTools++;

                    long toolDuration = System.currentTimeMillis() - toolStart;
                    records.add(ToolCallRecord.builder()
                            .round(round + 1)
                            .toolName(tc.getName())
                            .arguments(args)
                            .success(curated.success())
                            .result(curated.success() ? curated.content() : curated.errorMessage())
                            .durationMs(toolDuration)
                            .metadata(curated.metadata())
                            .build());

                    // 记录 tool 结果消息
                    appendToolResultMessage(conversation, tc, curated);

                    log.info("ToolCallingService: {} executed (success={}, duration={}ms)",
                            tc.getName(), toolResult.success(), toolDuration);
                }

                if (executedTools >= toolCallingConfig.getMaxToolExecutions()) {
                    log.info("ToolCallingService: tool execution budget {} reached, summarizing",
                            toolCallingConfig.getMaxToolExecutions());
                    break;
                }

                // 继续下一轮，让 LLM 处理工具结果
                continue;
            }

            // ── LLM 返回了文本回复 (无工具调用) ──────────────
            if (response.getContent() != null && !response.getContent().isBlank()) {
                if (records.isEmpty()) {
                    return ToolCallingResult.builder()
                            .finalContent(response.getContent())
                            .totalTokens(totalTokens)
                            .toolCallRecords(records)
                            .durationMs(System.currentTimeMillis() - start)
                            .success(true)
                            .build();
                }

                // A tool-enabled decision response is not yet the final answer.  Run a dedicated
                // no-tool final pass so the same evidence instructions used by streaming requests
                // also cover the common "one search, then answer" synchronous path.
                log.info("ToolCallingService round {}: validating final answer against tool results",
                        round + 1);
                break;
            }

            // 空回复，终止循环
            break;
        }

        if (timedOut) {
            log.warn("ToolCallingService: request timeout reached, returning fallback");
            return ToolCallingResult.builder()
                    .finalContent("抱歉，请求处理超时，请稍后重试或简化问题。")
                    .totalTokens(totalTokens)
                    .cachedTokens(cachedTokens)
                    .cacheWriteTokens(cacheWriteTokens)
                    .toolCallRecords(records)
                    .durationMs(System.currentTimeMillis() - start)
                    .success(false)
                    .errorMessage("Request timeout")
                    .build();
        }
        if (budgetExceeded) {
            log.warn("ToolCallingService: total token budget {} exceeded, returning fallback",
                    toolCallingConfig.getMaxTotalTokens());
            return ToolCallingResult.builder()
                    .finalContent("抱歉，本次请求的 Token 预算已用完，请简化问题或稍后重试。")
                    .totalTokens(totalTokens)
                    .cachedTokens(cachedTokens)
                    .cacheWriteTokens(cacheWriteTokens)
                    .toolCallRecords(records)
                    .durationMs(System.currentTimeMillis() - start)
                    .success(false)
                    .errorMessage("Max total tokens exceeded")
                    .build();
        }

        // Tool budget/rounds/repeated calls, or a tool-enabled decision response, all converge on
        // one no-tool answer pass grounded in the collected results.
        log.info("ToolCallingService: generating final answer from collected tool results");
        try {
            curateConversation(conversation);
            LlmParam finalParam = LlmParam.builder()
                    .model(model != null && !model.isBlank() ? model : client.getModelName())
                    .systemPrompt(finalAnswerSystemPrompt(systemPrompt))
                    .messages(new ArrayList<>(conversation))
                    .temperature(0.3)
                    .maxTokens(toolCallingConfig.getPerRoundMaxTokens())
                    .cacheKey(opts.cacheKey())
                    .cacheSystemBreakpoint(true)
                    .build();
            LlmResponse finalResp = client.chatSync(finalParam);
            if (finalResp.isSuccess() && finalResp.getContent() != null && !finalResp.getContent().isBlank()) {
                if (finalResp.getTokenUsage() != null) {
                    totalTokens += finalResp.getTokenUsage().getTotalTokens();
                    cachedTokens += finalResp.getTokenUsage().getCachedTokens();
                    cacheWriteTokens += finalResp.getTokenUsage().getCacheWriteTokens();
                }
                return ToolCallingResult.builder()
                        .finalContent(finalResp.getContent())
                        .totalTokens(totalTokens)
                        .cachedTokens(cachedTokens)
                        .cacheWriteTokens(cacheWriteTokens)
                        .toolCallRecords(records)
                        .durationMs(System.currentTimeMillis() - start)
                        .success(true)
                        .build();
            }
        } catch (Exception e) {
            log.warn("ToolCallingService: final summary call failed: {}", e.getMessage());
        }

        // 兜底：总结调用失败时才输出提示文案
        return ToolCallingResult.builder()
                .finalContent("工具调用已结束，但未获得最终回复。"
                        + "已执行的工具: " + records.stream()
                        .map(ToolCallRecord::getToolName)
                        .collect(Collectors.joining(", ")))
                .totalTokens(totalTokens)
                .cachedTokens(cachedTokens)
                .cacheWriteTokens(cacheWriteTokens)
                .toolCallRecords(records)
                .durationMs(System.currentTimeMillis() - start)
                .success(false)
                .errorMessage("Max tool calling rounds exceeded")
                .build();
    }

    /**
     * 执行带工具调用的对话 (流式版) — v0.4 混合编排（Flux 组合，无嵌套订阅）
     *
     * 结构：决策轮使用 chatSync 获取工具调用决策（工具轮次通常无正文输出）；
     * 最终回答轮同样复用 chatSync（底层封装为 Flux），一次性下发完整回答。
     *
     * 每一轮工具执行前推送 tool_call/status 事件，完成后推送 tool_result 事件，
     * 工具事件与最终回答会持续推送；同步路由/决策轮本身不输出 token，避免分片解析工具参数。
     *
     * 输出事件流（字符串）：
     * - "[思考] xxx"                    → 推理内容（透传给前端 reasoning 事件）
     * - 纯文本块                         → 最终回答增量（透传给前端 content 事件）
     * - "[EVENT]{json}" type=tool_call  → 工具调用开始（名称+参数）
     * - "[EVENT]{json}" type=status     → 执行状态提示
     * - "[EVENT]{json}" type=tool_result→ 工具执行结果（成功/失败/耗时/结果摘要）
     *
     * @return 流式事件 Flux
     */
    public Flux<String> executeWithToolsStream(
            BaseLlmClient client,
            String model,
            String systemPrompt,
            String userMessage,
            List<Map<String, String>> history) {
        return executeWithToolsStream(client, model, systemPrompt, userMessage, history,
                ToolCallingOptions.none());
    }

    /** Stream tool orchestration with cache key and tool exclusion options. */
    public Flux<String> executeWithToolsStream(
            BaseLlmClient client,
            String model,
            String systemPrompt,
            String userMessage,
            List<Map<String, String>> history,
            ToolCallingOptions options) {
        return executeWithToolsStream(client, model, systemPrompt, userMessage, history,
                options, usage -> { });
    }

    /** Stream tool orchestration with cache key, tool exclusion options and token usage callback. */
    public Flux<String> executeWithToolsStream(
            BaseLlmClient client,
            String model,
            String systemPrompt,
            String userMessage,
            List<Map<String, String>> history,
            ToolCallingOptions options,
            Consumer<LlmResponse.TokenUsage> usageSink) {

        return Flux.defer(() -> {
            ToolCallingOptions opts = options == null ? ToolCallingOptions.none() : options;
            Consumer<LlmResponse.TokenUsage> sink = usageSink == null ? usage -> { } : usageSink;

            // The request deadline starts before the synchronous router call so that tool
            // selection consumes the same wall-clock budget as the rest of the orchestration.
            long start = System.currentTimeMillis();
            long deadline = toolCallingConfig.getRequestTimeoutMs() > 0
                    ? start + toolCallingConfig.getRequestTimeoutMs()
                    : Long.MAX_VALUE;

            List<Map<String, String>> conversation = new ArrayList<>();
            if (history != null) {
                conversation.addAll(history);
            }
            conversation.add(Map.of("role", "user", "content", userMessage));

            AtomicLong totalTokens = new AtomicLong();
            List<ToolDefinition> availableTools = enabledTools(opts.excludedTools());

            // The router is deliberately synchronous so tool names and JSON arguments are
            // always complete. Emit a status event first so a slow router does not leave the
            // client with a silent stream while preserving that parsing boundary.
            Flux<String> routingStatus = Flux.just(EVENT_PREFIX + buildStatusJson(
                    "正在分析请求并选择工具..."));
            Flux<String> orchestration = Flux.defer(() -> {
                ToolRouting routing = routeTools(client, model, userMessage, availableTools);
                // A cancelled/timed-out subscription can interrupt the boundedElastic worker
                // while the blocking router call is in progress. Do not start a second LLM call
                // after that interruption; the outer timeout/cancellation owns the response.
                if (Thread.currentThread().isInterrupted()) {
                    log.debug("Tool stream cancelled while routing tools");
                    return Flux.empty();
                }
                if (routing.usage() != null) {
                    sink.accept(routing.usage());
                    totalTokens.addAndGet(routing.usage().getTotalTokens());
                }
                if (isDeadlineExceeded(deadline)) {
                    log.warn("Tool stream: request timeout reached during tool routing");
                    return timeoutFlux();
                }
                if (isTokenBudgetExceeded(totalTokens.get())) {
                    log.warn("Tool stream: total token budget {} exceeded during tool routing",
                            toolCallingConfig.getMaxTotalTokens());
                    return tokenBudgetFlux();
                }
                List<Map<String, Object>> toolDefinitions = toOpenAiToolFormats(routing.tools());
                Map<String, ToolExecutor.ToolResult> executedResults = new ConcurrentHashMap<>();
                if (toolDefinitions.isEmpty()) {
                    return answerWithoutToolsFlux(client, model, systemPrompt, conversation, opts, deadline,
                            totalTokens, sink);
                }

                log.info("ToolCallingService stream: routed {} candidate tool(s)", toolDefinitions.size());
                AtomicInteger failedTools = new AtomicInteger(0);
                return runToolRound(client, model, systemPrompt, conversation, 0, toolDefinitions, failedTools,
                        new AtomicInteger(0), new AtomicInteger(0), deadline, executedResults, totalTokens,
                        opts, sink);
            });
            return Flux.concat(routingStatus, orchestration);
        });
    }

    /**
     * 执行一轮工具调用循环（Flux 组合驱动，每轮异步衔接）
     */
    private Flux<String> runToolRound(BaseLlmClient client, String model, String systemPrompt,
                                      List<Map<String, String>> conversation, int round,
                                      List<Map<String, Object>> toolDefinitions,
                                      AtomicInteger failedTools, AtomicInteger duplicateRounds,
                                      AtomicInteger executedTools,
                                      long deadline,
                                      Map<String, ToolExecutor.ToolResult> executedResults,
                                      AtomicLong totalTokens,
                                      ToolCallingOptions options,
                                      Consumer<LlmResponse.TokenUsage> usageSink) {
        if (isDeadlineExceeded(deadline)) {
            log.warn("Tool stream: request timeout reached, stopping");
            return timeoutFlux();
        }
        if (isTokenBudgetExceeded(totalTokens.get())) {
            log.warn("Tool stream: total token budget {} exceeded, stopping",
                    toolCallingConfig.getMaxTotalTokens());
            return tokenBudgetFlux();
        }
        if (round >= toolCallingConfig.getMaxToolRounds()) {
            log.warn("Tool stream: max rounds {} reached, answering with collected tool results",
                    toolCallingConfig.getMaxToolRounds());
            // 达到轮次上限：让 LLM 基于已有上下文（含各轮工具结果）流式回答，而不是输出错误提示；
            // onErrorReturn 兜底：LLM 调用失败时输出友好文本而非 error 事件
            return finalAnswerFlux(client, model, systemPrompt, conversation, options, deadline,
                    totalTokens, usageSink)
                    .onErrorReturn("抱歉，暂时无法获取最终回答，请稍后重试或简化问题。");
        }

        // 工具连续失败过多：跳过工具调用，直接让 LLM 基于已有上下文流式回答
        if (failedTools.get() >= toolCallingConfig.getMaxConsecutiveToolFailures()) {
            log.info("Tool stream: {} consecutive tool failures, skipping tools and answering directly",
                    failedTools.get());
            return finalAnswerFlux(client, model, systemPrompt, conversation, options, deadline,
                    totalTokens, usageSink);
        }

        if (executedTools.get() >= toolCallingConfig.getMaxToolExecutions()) {
            log.info("Tool stream: tool execution budget {} reached, answering with collected results",
                    toolCallingConfig.getMaxToolExecutions());
            return finalAnswerFlux(client, model, systemPrompt, conversation, options, deadline,
                    totalTokens, usageSink);
        }

        // ── 决策轮：同步调用快速获取工具调用决策 ────────────────
        curateConversation(conversation);
        LlmParam param = LlmParam.builder()
                .model(model != null && !model.isBlank() ? model : client.getModelName())
                .systemPrompt(systemPrompt)
                .messages(new ArrayList<>(conversation))
                .tools(toolDefinitions)
                .toolChoice("auto")
                .temperature(0.7)
                .maxTokens(toolCallingConfig.getPerRoundMaxTokens())
                .cacheKey(options.cacheKey())
                .cacheSystemBreakpoint(true)
                .build();

        LlmResponse response = client.chatSync(param);

        if (!response.isSuccess()) {
            log.warn("ToolCallingService stream: model call failed: {}", response.getErrorMessage());
            return Flux.just("抱歉，模型服务暂时不可用，请稍后重试。");
        }

        if (response.getTokenUsage() != null) {
            usageSink.accept(response.getTokenUsage());
            totalTokens.addAndGet(response.getTokenUsage().getTotalTokens());
        }
        if (isTokenBudgetExceeded(totalTokens.get())) {
            log.warn("Tool stream: total token budget {} exceeded after round {}, stopping",
                    toolCallingConfig.getMaxTotalTokens(), round + 1);
            return tokenBudgetFlux();
        }

        // ── LLM 要求调用工具 ────────────────────
        // 部分模型（如 deepseek-v4-flash）偶发将工具调用输出为 <invoke> XML 文本而非
        // 结构化 tool_calls，此处做兜底解析，避免 XML 原文流入最终回答
        List<LlmResponse.ToolCall> toolCalls = response.hasToolCalls()
                ? response.getToolCalls()
                : parseXmlToolCalls(response.getContent());
        if (!toolCalls.isEmpty()) {
            // 重复工具调用检测：与上一轮完全相同的调用序列连续出现时终止循环，
            // 让 LLM 基于已有工具结果直接回答（避免同一查询反复搜索）
            if (isDuplicateToolCalls(conversation, toolCalls)) {
                duplicateRounds.incrementAndGet();
                log.warn("Tool stream: duplicate tool calls round {}, count={}",
                        round + 1, duplicateRounds.get());
                if (duplicateRounds.get() >= toolCallingConfig.getMaxDuplicateRounds()) {
                    log.warn("Tool stream: duplicate tool calls exceeded limit, answering directly");
                    return finalAnswerFlux(client, model, systemPrompt, conversation, options, deadline,
                            totalTokens, usageSink);
                }
            } else {
                duplicateRounds.set(0);
            }
            log.info("ToolCallingService stream round {}: {} tool calls requested",
                    round + 1, toolCalls.size());

            // 记录 assistant 的工具调用消息
            Map<String, String> assistantMsg = new LinkedHashMap<>();
            assistantMsg.put("role", "assistant");
            // 清除决策轮 content 中的 XML 工具调用文本，避免下一轮模型复读（history poisoning）
            assistantMsg.put("content", cleanXmlToolCalls(response.getContent()));
            try {
                assistantMsg.put("tool_calls", objectMapper.writeValueAsString(toolCalls.stream()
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

            // 工具事件序列：先发 tool_call/status（工具执行前），
            // 工具执行（defer 中阻塞）完成后发 tool_result，
            // 再异步衔接下一轮 —— 全部为 Flux 组合，无嵌套订阅
            Flux<String> roundFlux = Flux.empty();
            for (LlmResponse.ToolCall tc : toolCalls) {
                if (isDeadlineExceeded(deadline)) {
                    appendToolResultMessage(conversation, tc, timeoutResult());
                    roundFlux = Flux.concat(roundFlux, Flux.just(EVENT_PREFIX + buildStatusJson(
                            "请求处理超时，已停止后续工具调用...")));
                    continue;
                }
                if (!isToolApproved(tc)) {
                    ToolExecutor.ToolResult denied = approvalDeniedResult(tc);
                    appendToolResultMessage(conversation, tc, denied);
                    failedTools.incrementAndGet();
                    roundFlux = Flux.concat(roundFlux,
                            Flux.just(EVENT_PREFIX + buildToolCallJson(tc, round + 1)),
                            Flux.just(EVENT_PREFIX + buildStatusJson(
                                    "工具需要审批，已被阻止执行: " + tc.getName())),
                            Flux.just(EVENT_PREFIX + buildToolResultJson(
                                    tc, denied, 0, round + 1)));
                    continue;
                }

                String idempotencyKey = idempotencyKey(tc, parseToolArguments(tc.getArguments()));
                ToolExecutor.ToolResult cached = executedResults.get(idempotencyKey);
                if (cached != null) {
                    appendToolResultMessage(conversation, tc, cached);
                    roundFlux = Flux.concat(roundFlux,
                            Flux.just(EVENT_PREFIX + buildToolCallJson(tc, round + 1)),
                            Flux.just(EVENT_PREFIX + buildStatusJson("检测到重复工具调用，复用已有结果")),
                            Flux.just(EVENT_PREFIX + buildToolResultJson(
                                    tc, cached, cached.durationMs(), round + 1)));
                    continue;
                }

                boolean executionReserved = tryReserveToolExecution(executedTools);
                if (!executionReserved) {
                    // Keep the tool protocol complete for the next model request without emitting
                    // a call/result pair for work that was never actually executed.
                    appendToolResultMessage(conversation, tc, toolBudgetExceededResult());
                    roundFlux = Flux.concat(roundFlux, Flux.just(EVENT_PREFIX + buildStatusJson(
                            "工具调用预算已用完，正在基于已有结果生成回答...")));
                    continue;
                }

                String tcJson = EVENT_PREFIX + buildToolCallJson(tc, round + 1);
                String statusJson = EVENT_PREFIX + buildStatusJson("正在调用工具 " + tc.getName() + " ...");
                Flux<String> execAndResult = Flux.defer(() -> {
                    long toolStart = System.currentTimeMillis();
                    Map<String, Object> args = parseToolArguments(tc.getArguments());
                    ToolExecutor.ToolResult toolResult;
                    try {
                        toolResult = toolRegistry.executeTool(tc.getName(), args);
                    } catch (Exception e) {
                        log.error("Tool execution threw: {}", tc.getName(), e);
                        toolResult = new ToolExecutor.ToolResult(
                                false, null, "工具执行异常: " + e.getMessage(),
                                System.currentTimeMillis() - toolStart);
                    }
                    long toolDuration = System.currentTimeMillis() - toolStart;

                    ToolExecutor.ToolResult curated = curateToolResult(toolResult);
                    executedResults.put(idempotencyKey, curated);
                    // 记录 tool 结果消息（下一轮对话上下文需要）
                    appendToolResultMessage(conversation, tc, curated);

                    log.info("ToolCallingService stream: {} executed (success={}, duration={}ms)",
                            tc.getName(), toolResult.success(), toolDuration);
                    if (toolResult.success()) {
                        // 工具成功后重置失败计数（"连续失败"而非"累计失败"）
                        failedTools.set(0);
                    } else {
                        failedTools.incrementAndGet();
                    }
                    return Flux.just(EVENT_PREFIX + buildToolResultJson(
                            tc, toolResult, toolDuration, round + 1));
                });
                roundFlux = Flux.concat(roundFlux, Flux.just(tcJson, statusJson), execAndResult);
            }

            // 全部工具完成后，异步衔接下一轮（defer 延迟订阅，避免递归栈溢出）
            return Flux.concat(roundFlux,
                    Flux.defer(() -> runToolRound(client, model, systemPrompt,
                            conversation, round + 1, toolDefinitions, failedTools, duplicateRounds,
                            executedTools, deadline, executedResults, totalTokens, options, usageSink)));
        }

        // ── 最终回答：真流式（不带 tools，单层 Flux 与普通对话路径一致）──
        log.info("ToolCallingService stream round {}: final answer (streaming)", round + 1);
        return finalAnswerFlux(client, model, systemPrompt, conversation, options, deadline,
                totalTokens, usageSink);
    }

    /**
     * 清理 LLM 偶发输出的 XML 工具调用文本（<invoke>...</invoke> 及全角竖线变体）。
     * 与前端 cleanToolInvokeXml 保持同一语义。
     */
    private String cleanXmlToolCalls(String content) {
        if (content == null || !content.contains("invoke")) {
            return content;
        }
        return content
                .replaceAll("[<＜][|｜]*tool_calls[>＞][\\s\\S]*?[<＜][/／][|｜]*tool_calls[>＞]", "")
                .replaceAll("[<＜][|｜]*invoke[\\s\\S]*?[<＜][/／][|｜]*invoke[>＞]", "")
                .replaceAll("(?m)^[<＜][|｜]*(?:invoke|parameter|tool_calls)[^>\\n]*>[^<\\n]*$", "")
                .replaceAll("\\n{3,}", "\\n\\n")
                .trim();
    }

    /**
     * 检测当前轮工具调用序列是否与对话历史中上一轮的调用序列完全相同。
     * 用于终止模型反复调用同一工具/同一参数的循环。
     */
    private boolean isDuplicateToolCalls(List<Map<String, String>> conversation,
                                         List<LlmResponse.ToolCall> toolCalls) {
        if (toolCalls == null || toolCalls.isEmpty()) {
            return false;
        }
        String current = normalizeToolCallsJson(toolCalls.stream()
                .map(tc -> {
                    Map<String, String> m = new LinkedHashMap<>();
                    m.put("name", tc.getName());
                    m.put("arguments", tc.getArguments());
                    return m;
                })
                .collect(Collectors.toList()));
        if (current == null) {
            return false;
        }
        for (int i = conversation.size() - 1; i >= 0; i--) {
            Map<String, String> msg = conversation.get(i);
            if ("assistant".equals(msg.get("role")) && msg.containsKey("tool_calls")) {
                String previous = normalizeToolCallsJson(msg.get("tool_calls"));
                return previous != null && previous.equals(current);
            }
        }
        return false;
    }

    /**
     * 将工具调用列表归一化为 [{name, arguments}] 的 JSON 序列化。
     * 兼容 conversation 中两种格式：完整格式 [{id,type,function:{name,arguments}}]
     * 与平铺格式 [{name, arguments}]；使用 LinkedHashMap 固定键序，保证比较稳定。
     */
    private String normalizeToolCallsJson(Object toolCalls) {
        if (toolCalls == null) {
            return null;
        }
        try {
            JsonNode arr = toolCalls instanceof String str
                    ? objectMapper.readTree(str)
                    : objectMapper.valueToTree(toolCalls);
            List<Map<String, String>> normalized = new ArrayList<>();
            if (arr != null && arr.isArray()) {
                for (JsonNode call : arr) {
                    JsonNode fn = call.get("function");
                    Map<String, String> m = new LinkedHashMap<>();
                    if (fn != null && fn.isObject()) {
                        m.put("name", fn.path("name").asText(""));
                        m.put("arguments", fn.path("arguments").asText(""));
                    } else {
                        m.put("name", call.path("name").asText(""));
                        m.put("arguments", call.path("arguments").asText(""));
                    }
                    normalized.add(m);
                }
            }
            return objectMapper.writeValueAsString(normalized);
        } catch (Exception e) {
            log.debug("normalizeToolCallsJson failed: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 解析模型输出的 XML 风格工具调用（Anthropic invoke 格式兜底）。
     * 格式示例：<invoke name="web_search"><parameter name="query">xxx</parameter></invoke>
     *
     * @return 解析出的工具调用列表；无 XML 调用时返回空列表
     */
    private List<LlmResponse.ToolCall> parseXmlToolCalls(String content) {
        List<LlmResponse.ToolCall> result = new ArrayList<>();
        if (content == null || !content.contains("<invoke")) {
            return result;
        }
        Pattern invokePattern = Pattern.compile(
                "<[|｜]*invoke\\s+name=\"([^\"]+)\"[^>]*>([\\s\\S]*?)</[|｜]*invoke>",
                Pattern.CASE_INSENSITIVE);
        Matcher invokeMatcher = invokePattern.matcher(content);
        while (invokeMatcher.find()) {
            String name = invokeMatcher.group(1).trim();
            String body = invokeMatcher.group(2);
            if (name.isEmpty()) {
                continue;
            }
            try {
                Map<String, Object> args = new LinkedHashMap<>();
                Pattern paramPattern = Pattern.compile(
                        "<[|｜]*parameter\\s+name=\"([^\"]+)\"[^>]*>([\\s\\S]*?)</[|｜]*parameter>",
                        Pattern.CASE_INSENSITIVE);
                Matcher paramMatcher = paramPattern.matcher(body);
                while (paramMatcher.find()) {
                    args.put(paramMatcher.group(1).trim(), paramMatcher.group(2).trim());
                }
                String argsJson = objectMapper.writeValueAsString(args);
                result.add(new LlmResponse.ToolCall(
                        "xml_" + (result.size() + 1), name, argsJson));
            } catch (JsonProcessingException e) {
                log.warn("Failed to serialize XML tool arguments: {}", e.getMessage());
            }
        }
        if (!result.isEmpty()) {
            log.info("Parsed {} XML-style tool call(s) from decision content", result.size());
        }
        return result;
    }

    /**
     * 最终回答轮：不带 tools，复用 chatSync（chatStream 底层即同步调用），一次性下发完整回答。
     */
    private Flux<String> finalAnswerFlux(BaseLlmClient client, String model, String systemPrompt,
                                         List<Map<String, String>> conversation,
                                         ToolCallingOptions options,
                                         long deadline,
                                         AtomicLong totalTokens,
                                         Consumer<LlmResponse.TokenUsage> usageSink) {
        if (isDeadlineExceeded(deadline)) {
            return Flux.just("抱歉，请求处理超时，请稍后重试或简化问题。");
        }
        curateConversation(conversation);
        LlmParam finalParam = LlmParam.builder()
                .model(model != null && !model.isBlank() ? model : client.getModelName())
                .systemPrompt(finalAnswerSystemPrompt(systemPrompt))
                .messages(new ArrayList<>(conversation))
                .temperature(0.7)
                .maxTokens(toolCallingConfig.getPerRoundMaxTokens())
                .cacheKey(options.cacheKey())
                .cacheSystemBreakpoint(true)
                .build();
        AtomicReference<LlmResponse.TokenUsage> lastUsage = new AtomicReference<>();
        Flux<String> answerFlux = client.chatStream(finalParam, usage -> {
                    if (usageSink != null) {
                        usageSink.accept(usage);
                    }
                    lastUsage.set(usage);
                })
                .doOnComplete(() -> {
                    LlmResponse.TokenUsage usage = lastUsage.get();
                    if (usage != null) {
                        totalTokens.addAndGet(usage.getTotalTokens());
                    }
                });
        if (toolCallingConfig.getRequestTimeoutMs() > 0) {
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) {
                return Flux.just("抱歉，请求处理超时，请稍后重试或简化问题。");
            }
            answerFlux = answerFlux.timeout(Duration.ofMillis(remaining),
                    Flux.just("抱歉，请求处理超时，请稍后重试或简化问题。"));
        }
        return answerFlux;
    }

    /** 获取所有已启用且有执行器的工具定义。 */
    private List<ToolDefinition> enabledTools(Set<String> excludedTools) {
        return toolRegistry.getAllTools().stream()
                .filter(t -> toolRegistry.getExecutor(t.getName()) != null)
                .filter(t -> excludedTools == null || !excludedTools.contains(t.getName()))
                .collect(Collectors.toList());
    }

    private List<Map<String, Object>> toOpenAiToolFormats(List<ToolDefinition> tools) {
        return tools.stream().map(this::toOpenAiToolFormat).collect(Collectors.toList());
    }

    private ToolRouting routeTools(BaseLlmClient client, String model, String userMessage,
                                   List<ToolDefinition> availableTools) {
        if (availableTools.isEmpty()) {
            return new ToolRouting(List.of(), null);
        }
        String summaries = availableTools.stream()
                .map(tool -> "- " + tool.getName() + ": "
                        + abbreviate(tool.getDescription(), TOOL_SUMMARY_DESCRIPTION_MAX_CHARS))
                .collect(Collectors.joining("\n"));
        LlmParam param = LlmParam.builder()
                .model(model != null && !model.isBlank() ? model : client.getModelName())
                .systemPrompt(TOOL_ROUTER_INSTRUCTIONS + summaries)
                .messages(List.of(Map.of("role", "user", "content", userMessage)))
                .temperature(0.0)
                .maxTokens(128)
                .build();
        LlmResponse response = client.chatSync(param);
        if (!response.isSuccess()) {
            log.warn("Tool router failed: {}", response.getErrorMessage());
            return new ToolRouting(List.of(), response.getTokenUsage());
        }
        Set<String> selectedNames = parseRoutedToolNames(response.getContent());
        boolean hasLookupTool = availableTools.stream().anyMatch(tool -> TOOL_RESULT_LOOKUP.equals(tool.getName()));
        int primaryToolLimit = hasLookupTool ? MAX_ROUTED_TOOLS - 1 : MAX_ROUTED_TOOLS;
        List<ToolDefinition> selected = availableTools.stream()
                .filter(tool -> selectedNames.contains(tool.getName()))
                .filter(tool -> !TOOL_RESULT_LOOKUP.equals(tool.getName()))
                .limit(primaryToolLimit)
                .collect(Collectors.toCollection(ArrayList::new));
        if (!selected.isEmpty() && hasLookupTool) {
            availableTools.stream()
                    .filter(tool -> TOOL_RESULT_LOOKUP.equals(tool.getName()))
                    .findFirst()
                    .ifPresent(selected::add);
        }
        if (selected.isEmpty() && selectedNames.contains(TOOL_RESULT_LOOKUP)) {
            availableTools.stream()
                    .filter(tool -> TOOL_RESULT_LOOKUP.equals(tool.getName()))
                    .findFirst()
                    .ifPresent(selected::add);
        }
        return new ToolRouting(selected, response.getTokenUsage());
    }

    private Set<String> parseRoutedToolNames(String content) {
        if (content == null || content.isBlank()) {
            return Set.of();
        }
        try {
            JsonNode tools = objectMapper.readTree(content).path("tools");
            if (!tools.isArray()) {
                return Set.of();
            }
            Set<String> names = new LinkedHashSet<>();
            for (JsonNode tool : tools) {
                if (tool.isTextual()) {
                    names.add(tool.asText());
                }
            }
            return names;
        } catch (JsonProcessingException e) {
            log.warn("Tool router returned invalid JSON");
            return Set.of();
        }
    }

    private String abbreviate(String text, int maxChars) {
        if (text == null || text.isBlank()) {
            return "";
        }
        return text.length() <= maxChars ? text : text.substring(0, maxChars) + "...";
    }

    private Map<String, Object> parseToolArguments(String argumentsJson) {
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> parsed = objectMapper.readValue(argumentsJson, Map.class);
            return parsed;
        } catch (JsonProcessingException e) {
            return Map.of("raw", argumentsJson);
        }
    }

    /** 构造 tool_call 事件 JSON */
    private String buildToolCallJson(LlmResponse.ToolCall tc, int round) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", "tool_call");
        data.put("round", round);
        data.put("name", tc.getName());
        Object args;
        try {
            args = objectMapper.readValue(tc.getArguments(), Object.class);
        } catch (Exception e) {
            args = tc.getArguments();
        }
        if (args != null) {
            data.put("arguments", args);
        }
        return writeEventJson(data);
    }

    /** 构造 tool_result 事件 JSON */
    private String buildToolResultJson(LlmResponse.ToolCall tc,
                                       ToolExecutor.ToolResult result,
                                       long durationMs, int round) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", "tool_result");
        data.put("round", round);
        data.put("name", tc.getName());
        Object args;
        try {
            args = objectMapper.readValue(tc.getArguments(), Object.class);
        } catch (Exception e) {
            args = tc.getArguments();
        }
        if (args != null) {
            data.put("arguments", args);
        }
        data.put("success", result.success());
        data.put("durationMs", durationMs);
        String resultText = result.success() ? result.content() : result.errorMessage();
        data.put("result", truncateText(resultText, 2000));
        appendToolResultMetadata(data, result.metadata());
        return writeEventJson(data);
    }

    /** 构造 status 事件 JSON */
    private String buildStatusJson(String message) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", "status");
        data.put("content", message);
        return writeEventJson(data);
    }

    private String writeEventJson(Map<String, Object> data) {
        try {
            return objectMapper.writeValueAsString(data);
        } catch (JsonProcessingException e) {
            log.warn("Failed to serialize stream event, using fallback", e);
            return "{\"type\":\"status\",\"content\":\"工具调用进行中...\"}";
        }
    }

    private void appendToolResultMessage(List<Map<String, String>> conversation,
                                         LlmResponse.ToolCall toolCall,
                                         ToolExecutor.ToolResult toolResult) {
        Map<String, String> toolMsg = new LinkedHashMap<>();
        toolMsg.put("role", "tool");
        toolMsg.put("tool_call_id", toolCall.getId());
        toolMsg.put("name", toolCall.getName());
        toolMsg.put("content", formatToolResultForContext(toolCall.getName(), toolResult));
        if (toolResult.metadata() != null && toolResult.metadata().containsKey("resultId")) {
            toolMsg.put("result_id", String.valueOf(toolResult.metadata().get("resultId")));
        }
        conversation.add(toolMsg);
    }

    /**
     * 大工具结果暂存：完整内容写入 ToolResultStore，上下文只保留预览 + result_id。
     * 模型需要细节时通过 tool_result_lookup 按需取回。
     */
    private ToolExecutor.ToolResult curateToolResult(ToolExecutor.ToolResult result) {
        if (!result.success() || result.content() == null
                || result.content().length() <= contextConfig.getToolResultMaxChars()) {
            return result;
        }
        String content = result.content();
        String id = toolResultStore.store(content, result.metadata());
        if (id == null) {
            return result;
        }
        String preview = content.length() <= contextConfig.getToolResultPreviewChars()
                ? content
                : content.substring(0, contextConfig.getToolResultPreviewChars());
        String curated = preview
                + "\n\n[完整结果已暂存，result_id=" + id
                + "；如需细节，请调用 tool_result_lookup 工具，参数 result_id=" + id
                + "（每次只取需要的片段，不要整段要求重复返回）]";
        Map<String, Object> metadata = new LinkedHashMap<>(result.metadata());
        metadata.put("resultId", id);
        return ToolExecutor.ToolResult.ok(curated, result.durationMs(), metadata);
    }

    private String formatToolResultForContext(String toolName, ToolExecutor.ToolResult result) {
        String content = result.success() ? result.content() : result.errorMessage();
        String status = result.success() ? "success" : "error";
        String resultId = result.metadata().get("resultId") instanceof String id
                ? "\nresult_id: " + id : "";
        return "tool: " + toolName + "\nstatus: " + status + resultId + "\nresult:\n"
                + (content == null ? "" : content);
    }

    /**
     * 上下文编辑（tool-result clearing）：当工具调用对话超过 Token 水位时，
     * 从最旧开始把工具结果替换为占位符，始终保留最近 N 条。
     * 被清理的结果仍可通过 tool_result_lookup 取回（未过期时）。
     */
    private void curateConversation(List<Map<String, String>> conversation) {
        if (conversation == null || conversation.isEmpty()
                || estimateConversationTokens(conversation) <= contextConfig.getConversationTokenBudget()) {
            return;
        }

        // 找出需要保留的最近 N 条 tool 消息
        int keepLast = Math.max(1, contextConfig.getKeepLastToolResults());
        int toolMessages = 0;
        for (int i = conversation.size() - 1; i >= 0; i--) {
            if ("tool".equals(conversation.get(i).get("role"))) {
                toolMessages++;
                if (toolMessages >= keepLast) {
                    break;
                }
            }
        }

        int cleared = 0;
        int toolIndexFromEnd = 0;
        for (int i = 0; i < conversation.size(); i++) {
            Map<String, String> msg = conversation.get(i);
            if (!"tool".equals(msg.get("role"))) {
                continue;
            }
            toolIndexFromEnd = 0;
            for (int j = i + 1; j < conversation.size(); j++) {
                if ("tool".equals(conversation.get(j).get("role"))) {
                    toolIndexFromEnd++;
                }
            }
            if (toolIndexFromEnd < keepLast) {
                continue; // 保留最近几条
            }
            if (isClearedToolResult(msg)) {
                continue;
            }
            String resultId = msg.get("result_id");
            String placeholder = resultId != null && !resultId.isBlank()
                    ? "[该工具结果已被清理以节省上下文；如需细节，请调用 tool_result_lookup 工具，参数 result_id="
                    + resultId + "。]"
                    : "[该工具结果已被清理以节省上下文；如需原始数据，请重新调用对应工具。]";
            msg.put("content", placeholder);
            cleared++;
            if (estimateConversationTokens(conversation) <= contextConfig.getConversationTokenBudget()) {
                break;
            }
        }
        if (cleared > 0) {
            log.info("ToolCallingService: cleared {} old tool result(s) to keep conversation under {} tokens",
                    cleared, contextConfig.getConversationTokenBudget());
        }
    }

    private boolean isClearedToolResult(Map<String, String> message) {
        String content = message.get("content");
        return content != null && content.startsWith("[该工具结果已被清理");
    }

    private long estimateConversationTokens(List<Map<String, String>> conversation) {
        long tokens = 0;
        for (Map<String, String> msg : conversation) {
            tokens += 4;
            if (msg.get("content") != null) {
                tokens += TokenUtil.estimateTokens(msg.get("content"));
            }
            if (msg.get("tool_calls") != null) {
                tokens += TokenUtil.estimateTokens(msg.get("tool_calls"));
            }
        }
        return tokens;
    }

    private ToolExecutor.ToolResult toolBudgetExceededResult() {
        return ToolExecutor.ToolResult.fail(
                "工具调用预算已用完，请基于已有工具结果给出最终回答。", 0);
    }

    private ToolExecutor.ToolResult timeoutResult() {
        return ToolExecutor.ToolResult.fail(
                "请求处理超时，已停止工具调用。", 0);
    }

    private ToolExecutor.ToolResult approvalDeniedResult(LlmResponse.ToolCall toolCall) {
        return ToolExecutor.ToolResult.fail(
                "工具需要审批，已被阻止执行: " + toolCall.getName()
                        + "。请将工具加入 myagent.tool-calling.approved-tools 后再试。", 0);
    }

    private boolean isDeadlineExceeded(long deadline) {
        return deadline != Long.MAX_VALUE && System.currentTimeMillis() > deadline;
    }

    private boolean isTokenBudgetExceeded(long totalTokens) {
        return toolCallingConfig.getMaxTotalTokens() > 0
                && totalTokens >= toolCallingConfig.getMaxTotalTokens();
    }

    private boolean isToolApproved(LlmResponse.ToolCall toolCall) {
        ToolDefinition definition = toolRegistry.getTool(toolCall.getName());
        boolean requiresApproval = definition != null && definition.isRequiresApproval()
                || toolCallingConfig.getRequiresApprovalTools().contains(toolCall.getName());
        if (!requiresApproval) {
            return true;
        }
        if ("disabled".equalsIgnoreCase(toolCallingConfig.getApprovalPolicy())) {
            return true;
        }
        return toolCallingConfig.getApprovedTools().contains(toolCall.getName());
    }

    private String idempotencyKey(LlmResponse.ToolCall toolCall, Map<String, Object> args) {
        try {
            Map<String, Object> normalized = args == null ? Map.of() : new TreeMap<>(args);
            return toolCall.getName() + "\n" + objectMapper.writeValueAsString(normalized);
        } catch (JsonProcessingException e) {
            return toolCall.getName() + "\n" + toolCall.getArguments();
        }
    }

    private Flux<String> timeoutFlux() {
        return Flux.concat(
                Flux.just(EVENT_PREFIX + buildStatusJson("请求处理超时，已停止工具调用...")),
                Flux.just("抱歉，请求处理超时，请稍后重试或简化问题。"));
    }

    private Flux<String> tokenBudgetFlux() {
        return Flux.concat(
                Flux.just(EVENT_PREFIX + buildStatusJson("Token 预算已用完，已停止工具调用...")),
                Flux.just("抱歉，本次请求的 Token 预算已用完，请简化问题或稍后重试。"));
    }

    private boolean tryReserveToolExecution(AtomicInteger executedTools) {
        while (true) {
            int current = executedTools.get();
            if (current >= toolCallingConfig.getMaxToolExecutions()) {
                return false;
            }
            if (executedTools.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    private String finalAnswerSystemPrompt(String systemPrompt) {
        String basePrompt = systemPrompt == null ? "" : systemPrompt.trim();
        return basePrompt.isEmpty()
                ? FINAL_ANSWER_INSTRUCTIONS.trim()
                : basePrompt + "\n\n" + FINAL_ANSWER_INSTRUCTIONS.trim();
    }

    private ToolCallingResult generateAnswerWithoutTools(BaseLlmClient client, String model, String systemPrompt,
                                                         List<Map<String, String>> conversation,
                                                         ToolCallingOptions options, long totalTokens,
                                                         long cachedTokens, long cacheWriteTokens,
                                                         List<ToolCallRecord> records, long start) {
        LlmParam param = LlmParam.builder()
                .model(model != null && !model.isBlank() ? model : client.getModelName())
                .systemPrompt(systemPrompt)
                .messages(new ArrayList<>(conversation))
                .temperature(0.3)
                .maxTokens(toolCallingConfig.getPerRoundMaxTokens())
                .cacheKey(options.cacheKey())
                .cacheSystemBreakpoint(true)
                .build();
        LlmResponse response = client.chatSync(param);
        if (response.getTokenUsage() != null) {
            totalTokens += response.getTokenUsage().getTotalTokens();
            cachedTokens += response.getTokenUsage().getCachedTokens();
            cacheWriteTokens += response.getTokenUsage().getCacheWriteTokens();
        }
        return ToolCallingResult.builder()
                .finalContent(response.isSuccess() && response.getContent() != null
                        ? response.getContent() : "抱歉，模型服务暂时不可用，请稍后重试。")
                .totalTokens(totalTokens)
                .cachedTokens(cachedTokens)
                .cacheWriteTokens(cacheWriteTokens)
                .toolCallRecords(records)
                .durationMs(System.currentTimeMillis() - start)
                .success(response.isSuccess())
                .errorMessage(response.getErrorMessage())
                .build();
    }

    private Flux<String> answerWithoutToolsFlux(BaseLlmClient client, String model, String systemPrompt,
                                                List<Map<String, String>> conversation,
                                                ToolCallingOptions options, long deadline,
                                                AtomicLong totalTokens,
                                                Consumer<LlmResponse.TokenUsage> usageSink) {
        if (isDeadlineExceeded(deadline)) {
            return Flux.just("抱歉，请求处理超时，请稍后重试或简化问题。");
        }
        LlmParam param = LlmParam.builder()
                .model(model != null && !model.isBlank() ? model : client.getModelName())
                .systemPrompt(systemPrompt)
                .messages(new ArrayList<>(conversation))
                .temperature(0.7)
                .maxTokens(toolCallingConfig.getPerRoundMaxTokens())
                .cacheKey(options.cacheKey())
                .cacheSystemBreakpoint(true)
                .build();
        AtomicReference<LlmResponse.TokenUsage> lastUsage = new AtomicReference<>();
        Flux<String> answerFlux = client.chatStream(param, usage -> {
                    if (usageSink != null) {
                        usageSink.accept(usage);
                    }
                    lastUsage.set(usage);
                })
                .doOnComplete(() -> {
                    LlmResponse.TokenUsage usage = lastUsage.get();
                    if (usage != null) {
                        totalTokens.addAndGet(usage.getTotalTokens());
                    }
                });
        if (toolCallingConfig.getRequestTimeoutMs() > 0) {
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) {
                return Flux.just("抱歉，请求处理超时，请稍后重试或简化问题。");
            }
            answerFlux = answerFlux.timeout(Duration.ofMillis(remaining),
                    Flux.just("抱歉，请求处理超时，请稍后重试或简化问题。"));
        }
        return answerFlux;
    }

    private void appendToolResultMetadata(Map<String, Object> event,
                                          Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return;
        }
        // Tool results may contain arbitrary data.  Only expose stable, non-sensitive UI fields.
        for (String key : List.of("executionStatus", "provider", "degraded", "resultCount",
                "relevantCount", "evidenceFound")) {
            if (metadata.containsKey(key)) {
                event.put(key, metadata.get(key));
            }
        }
    }

    private String truncateText(String text, int maxLen) {
        if (text == null) return "";
        return text.length() <= maxLen ? text : text.substring(0, maxLen) + "...(截断)";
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
     * 检查是否存在可用工具（排除指定工具，用于子 Agent 防递归判断）
     */
    public boolean hasAvailableToolsExcept(Set<String> excludedTools) {
        return toolRegistry.getAllTools().stream()
                .anyMatch(t -> toolRegistry.getExecutor(t.getName()) != null
                        && (excludedTools == null || !excludedTools.contains(t.getName())));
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
