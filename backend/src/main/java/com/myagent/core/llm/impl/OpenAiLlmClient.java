package com.myagent.core.llm.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.config.LlmConfig;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.StreamUtils;
import org.springframework.web.client.RestClient;
import reactor.core.publisher.Flux;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * OpenAI兼容接口客户端
 * 支持所有兼容OpenAI API的模型 (OpenAI / DeepSeek / 硅基流动 等)
 */
@Slf4j
public class OpenAiLlmClient extends BaseLlmClient {

    /** 流式 tool_calls 事件前缀（由 ToolCallingService 消费） */
    public static final String TOOL_CALLS_PREFIX = "[TOOL_CALLS]";


    private final LlmConfig config;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final URI completionsUri;
    /** 仅官方 OpenAI 端点才透传 prompt_cache_key/breakpoint，避免兼容服务报错 */
    private final boolean promptCacheSupported;

    public OpenAiLlmClient(LlmConfig config, RestClient.Builder restClientBuilder,
                           HttpClient outboundHttpClient, Executor healthCheckExecutor) {
        super(healthCheckExecutor);
        this.config = config;
        this.objectMapper = new ObjectMapper();
        String configuredBaseUrl = config != null ? config.getBaseUrl() : "https://api.openai.com";
        String baseUrl = normalizeBaseUrl(configuredBaseUrl);
        this.promptCacheSupported = baseUrl.contains("api.openai.com")
                || baseUrl.contains("api.openai.org");
        this.completionsUri = URI.create(baseUrl.endsWith("/chat/completions")
                ? baseUrl
                : baseUrl + (baseUrl.endsWith("/v1")
                ? "/chat/completions"
                : "/v1/chat/completions"));
        String apiKey = config != null ? config.getApiKey() : "";
        // 显式连接/读取超时：避免 LLM API 无响应时请求无限挂起（流式读取不受 readTimeout 影响，
        // 因为每次 read 都有数据到达；首 token 延迟上限由 readTimeout 控制）
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(outboundHttpClient);
        requestFactory.setReadTimeout(120_000);
        this.restClient = restClientBuilder
                .requestFactory(requestFactory)
                .baseUrl(baseUrl)
                .defaultHeader("Authorization", "Bearer " + apiKey)
                .defaultHeader("Content-Type", "application/json")
                .build();
    }

    @Override
    public LlmResponse chatSync(LlmParam param) {
        Map<String, Object> requestBody = null;
        try {
            requestBody = buildRequestBody(param, false);
            long startedAt = System.currentTimeMillis();
            log.info("LLM request start: mode=sync, model={}, input={}",
                    requestBody.get("model"), toJsonSafe(requestBody));
            String responseBody = restClient.post()
                    .uri(completionsUri)
                    .body(requestBody)
                    .exchange((request, response) -> requireSuccessfulResponse(response));
            LlmResponse response = parseResponse(responseBody);
            log.info("LLM response end: mode=sync, model={}, durationMs={}, output={}, usage={}",
                    response.getModel() != null ? response.getModel() : requestBody.get("model"),
                    System.currentTimeMillis() - startedAt,
                    responseBody,
                    response.getTokenUsage());
            return response;
        } catch (Exception e) {
            log.error("LLM response error: mode=sync, request={}", toJsonSafe(requestBody), e);
            return LlmResponse.error(e.getMessage());
        }
    }

    @Override
    public Flux<String> chatStream(LlmParam param) {
        return chatStream(param, usage -> { });
    }

    @Override
    public Flux<String> chatStream(LlmParam param, Consumer<LlmResponse.TokenUsage> usageSink) {
        return Flux.create(sink -> {
            long startedAt = System.currentTimeMillis();
            StringBuilder streamedOutput = new StringBuilder();
            StringBuilder streamedToolCalls = new StringBuilder();
            AtomicLong lastPromptTokens = new AtomicLong();
            AtomicLong lastCompletionTokens = new AtomicLong();
            AtomicLong lastTotalTokens = new AtomicLong();
            try {
                Map<String, Object> requestBody = buildRequestBody(param, true);
                log.info("LLM request start: mode=stream, model={}, input={}",
                        requestBody.get("model"), toJsonSafe(requestBody));

                restClient.post()
                        .uri(completionsUri)
                        .body(requestBody)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .exchange((clientRequest, clientResponse) -> {
                            if (clientResponse.getStatusCode().isError()) {
                                String errorBody = readResponseBody(clientResponse);
                                throw new IllegalStateException(formatHttpError(
                                        clientResponse.getStatusCode().value(), errorBody));
                            }
                            try (BufferedReader reader = new BufferedReader(
                                    new InputStreamReader(clientResponse.getBody(), StandardCharsets.UTF_8))) {
                                // 流式 tool_calls 增量累积 (OpenAI 兼容格式: 按 index 分片到达)
                                Map<Integer, Map<String, Object>> toolCallsAcc = new TreeMap<>();
                                String line;
                                while ((line = reader.readLine()) != null) {
                                    // 客户端已取消（前端断开/中断）：停止读取并释放连接
                                    if (sink.isCancelled()) {
                                        log.debug("OpenAI stream cancelled by downstream");
                                        break;
                                    }
                                    if (line.startsWith("data:")) {
                                        String data = line.startsWith("data: ")
                                                ? line.substring(6)
                                                : line.substring(5);
                                        data = data.trim();
                                        if ("[DONE]".equals(data)) {
                                            log.debug("OpenAI stream finished (received [DONE])");
                                            break;
                                        }
                                        if (data.isEmpty()) continue;

                                        try {
                                            @SuppressWarnings("unchecked")
                                            Map<String, Object> chunk = objectMapper.readValue(data, Map.class);
                                            @SuppressWarnings("unchecked")
                                            List<Map<String, Object>> choices =
                                                    (List<Map<String, Object>>) chunk.get("choices");
                                            if (choices != null && !choices.isEmpty()) {
                                                Map<String, Object> delta =
                                                        (Map<String, Object>) choices.get(0).get("delta");
                                                if (delta != null) {
                                                    String content = (String) delta.get("content");
                                                    // DeepSeek-R1 等推理模型可能有 reasoning_content
                                                    String reasoning = (String) delta.get("reasoning_content");
                                                    if (reasoning != null && !reasoning.isEmpty()) {
                                                        streamedOutput.append("[思考] ").append(reasoning);
                                                        // 推理内容用特殊前缀标记，前端可选择展示
                                                        sink.next("[思考] " + reasoning);
                                                    }
                                                    if (content != null && !content.isEmpty()) {
                                                        streamedOutput.append(content);
                                                        sink.next(content);
                                                    }
                                                    // tool_calls 增量累积 (OpenAI 兼容: id/name/arguments 分片到达)
                                                    @SuppressWarnings("unchecked")
                                                    List<Map<String, Object>> toolCallDeltas =
                                                            (List<Map<String, Object>>) delta.get("tool_calls");
                                                    if (toolCallDeltas != null) {
                                                        for (Map<String, Object> tc : toolCallDeltas) {
                                                            Number idxNum = (Number) tc.get("index");
                                                            int index = idxNum != null ? idxNum.intValue() : 0;
                                                            Map<String, Object> acc = toolCallsAcc.computeIfAbsent(
                                                                    index, k -> new HashMap<>());
                                                            if (tc.get("id") != null) {
                                                                acc.put("id", tc.get("id"));
                                                            }
                                                            @SuppressWarnings("unchecked")
                                                            Map<String, Object> fn = (Map<String, Object>) tc.get("function");
                                                            if (fn != null) {
                                                                if (fn.get("name") != null) {
                                                                    acc.put("name", fn.get("name"));
                                                                }
                                                                if (fn.get("arguments") instanceof String argsChunk
                                                                        && !argsChunk.isEmpty()) {
                                                                    StringBuilder buf = (StringBuilder) acc.computeIfAbsent(
                                                                            "arguments_buf", k -> new StringBuilder());
                                                                    buf.append(argsChunk);
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                                // 检查 finish_reason — 可能为 stop/length/tool_calls
                                                String finishReason = (String) choices.get(0).get("finish_reason");
                                                if (finishReason != null && !finishReason.isEmpty()) {
                                                    log.debug("OpenAI stream finish_reason={}", finishReason);
                                                }
                                            }
                                            // 流式末块通常携带 usage（OpenAI 需 stream_options.include_usage）
                                            Map<String, Object> usage = (Map<String, Object>) chunk.get("usage");
                                            if (usage != null && !usage.isEmpty() && usageSink != null) {
                                                LlmResponse.TokenUsage parsedUsage = parseStreamUsage(usage);
                                                lastPromptTokens.set(parsedUsage.getPromptTokens());
                                                lastCompletionTokens.set(parsedUsage.getCompletionTokens());
                                                lastTotalTokens.set(parsedUsage.getTotalTokens());
                                                usageSink.accept(parsedUsage);
                                            }
                                        } catch (Exception e) {
                                            log.debug("Skip unparseable SSE chunk: {}",
                                                    data.length() > 80 ? data.substring(0, 80) + "..." : data);
                                        }
                                    }
                                }
                                // 流结束后，若有累积的工具调用，以专用前缀事件发出（由 ToolCallingService 解析）
                                if (!toolCallsAcc.isEmpty()) {
                                    List<Map<String, Object>> toolCalls = new ArrayList<>();
                                    for (Map<String, Object> acc : toolCallsAcc.values()) {
                                        Map<String, Object> fn = new LinkedHashMap<>();
                                        fn.put("name", String.valueOf(acc.getOrDefault("name", "")));
                                        fn.put("arguments", acc.getOrDefault("arguments_buf", "").toString());
                                        Map<String, Object> call = new LinkedHashMap<>();
                                        call.put("id", String.valueOf(acc.getOrDefault("id", "")));
                                        call.put("type", "function");
                                        call.put("function", fn);
                                        toolCalls.add(call);
                                    }
                                    String toolCallsJson = objectMapper.writeValueAsString(toolCalls);
                                    streamedToolCalls.append(toolCallsJson);
                                    sink.next(TOOL_CALLS_PREFIX + toolCallsJson);
                                }
                                log.info("LLM response end: mode=stream, model={}, durationMs={}, output={}, toolCalls={}, usage={}",
                                        requestBody.get("model"), System.currentTimeMillis() - startedAt,
                                        streamedOutput, streamedToolCalls,
                                        "{promptTokens=" + lastPromptTokens.get()
                                                + ", completionTokens=" + lastCompletionTokens.get()
                                                + ", totalTokens=" + lastTotalTokens.get() + "}");
                            } catch (Exception e) {
                                log.error("LLM response error: mode=stream, partialOutput={}", streamedOutput, e);
                                sink.error(e);
                            }
                            sink.complete();
                            return null;
                        });
            } catch (Exception e) {
                log.error("LLM response error: mode=stream, partialOutput={}", streamedOutput, e);
                sink.error(e);
            }
        });
    }

    @Override
    protected boolean doHealthCheck() {
        try {
            // 简单健康检查：发送最小请求验证API可达
            Map<String, Object> body = new HashMap<>();
            body.put("model", getModelName());
            body.put("messages", List.of(Map.of("role", "user", "content", "ping")));
            body.put("max_tokens", 1);

            restClient.post()
                    .uri(completionsUri)
                    .body(body)
                    .exchange((request, response) -> requireSuccessfulResponse(response));
            return true;
        } catch (Exception e) {
            log.warn("OpenAI health check failed: {}", e.getMessage());
            return false;
        }
    }

    @Override
    public void refreshConfig() {
        log.info("OpenAI client config refreshed");
    }

    @Override
    public String getModelName() {
        return config != null ? config.getModel() : "gpt-4o";
    }

    @Override
    public String getProviderName() {
        return "openai";
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> buildRequestBody(LlmParam param, boolean stream) {
        Map<String, Object> body = new HashMap<>();
        body.put("model", param.getModel() != null ? param.getModel() : getModelName());
        String model = (String) body.get("model");
        // DeepSeek reasoning models reject the sampling controls accepted by
        // chat models. Omitting them lets the provider apply its own defaults.
        if (!isReasoningModel(model)) {
            body.put("temperature", param.getTemperature());
            body.put("top_p", param.getTopP());
        }
        body.put("max_tokens", param.getMaxTokens());
        body.put("stream", stream);

        // OpenAI 兼容服务默认不返回流式 usage，需显式开启后才会在末块带上 token 统计
        if (stream) {
            body.put("stream_options", Map.of("include_usage", true));
        }

        // Prompt Caching：仅官方 OpenAI 端点，且启用缓存时透传稳定前缀键
        if (promptCacheSupported && param.getCacheKey() != null
                && !param.getCacheKey().isBlank()) {
            body.put("prompt_cache_key", param.getCacheKey());
        }

        List<Map<String, Object>> messages = new ArrayList<>();

        // System prompt
        if (param.getSystemPrompt() != null && !param.getSystemPrompt().isBlank()) {
            Map<String, Object> sysMsg = new LinkedHashMap<>();
            sysMsg.put("role", "system");
            sysMsg.put("content", renderContentBlock(
                    param.getSystemPrompt(),
                    Boolean.TRUE.equals(param.getCacheSystemBreakpoint()),
                    model));
            messages.add(sysMsg);
        }

        // History messages — support both String and Object values (for tool calls)
        if (param.getMessages() != null) {
            for (Map<String, String> msg : param.getMessages()) {
                Map<String, Object> msgObj = new LinkedHashMap<>();
                msgObj.put("role", msg.get("role"));

                // Handle tool messages with tool_call_id
                if ("tool".equals(msg.get("role")) && msg.containsKey("tool_call_id")) {
                    msgObj.put("tool_call_id", msg.get("tool_call_id"));
                    msgObj.put("content", msg.get("content"));
                }
                // Handle assistant messages with tool_calls
                else if ("assistant".equals(msg.get("role")) && msg.containsKey("tool_calls")) {
                    msgObj.put("content", renderContentBlock(
                            msg.getOrDefault("content", null),
                            false,
                            model));
                    // tool_calls are stored as JSON string, parse it
                    try {
                        Object toolCallsParsed = objectMapper.readValue(msg.get("tool_calls"), List.class);
                        msgObj.put("tool_calls", toolCallsParsed);
                    } catch (Exception e) {
                        msgObj.put("content", msg.get("content"));
                    }
                } else {
                    msgObj.put("content", renderContentBlock(
                            msg.get("content"),
                            "system".equals(msg.get("role"))
                                    && "true".equals(msg.get("cache_breakpoint")),
                            model));
                }
                messages.add(msgObj);
            }
        }

        body.put("messages", messages);

        // Tools (function calling) — OpenAI/Anthropic 标准格式
        if (param.getTools() != null && !param.getTools().isEmpty()) {
            body.put("tools", param.getTools());
            // tool_choice: "auto" lets the model decide whether to call a tool
            body.put("tool_choice", param.getToolChoice() != null ? param.getToolChoice() : "auto");
        }

        // Stop tokens
        if (param.getStop() != null && !param.getStop().isEmpty()) {
            body.put("stop", param.getStop());
        }

        return body;
    }

    /** 解析流式末块的 usage（OpenAI 兼容格式） */
    private LlmResponse.TokenUsage parseStreamUsage(Map<String, Object> usage) {
        Map<String, Object> promptDetails = (Map<String, Object>) usage.get("prompt_tokens_details");
        long cachedTokens = promptDetails != null
                && promptDetails.get("cached_tokens") != null
                ? ((Number) promptDetails.get("cached_tokens")).longValue()
                : 0;
        long cacheWriteTokens = promptDetails != null
                && promptDetails.get("cache_write_tokens") != null
                ? ((Number) promptDetails.get("cache_write_tokens")).longValue()
                : 0;
        return LlmResponse.TokenUsage.builder()
                .promptTokens(usage.get("prompt_tokens") != null
                        ? ((Number) usage.get("prompt_tokens")).longValue() : 0)
                .completionTokens(usage.get("completion_tokens") != null
                        ? ((Number) usage.get("completion_tokens")).longValue() : 0)
                .totalTokens(usage.get("total_tokens") != null
                        ? ((Number) usage.get("total_tokens")).longValue() : 0)
                .cachedTokens(cachedTokens)
                .cacheWriteTokens(cacheWriteTokens)
                .build();
    }

    /**
     * 渲染消息 content：GPT-5.6+ 支持在稳定块末尾放显式缓存断点；
     * 其他模型保持纯字符串，避免兼容服务报错。
     */
    private Object renderContentBlock(String content, boolean breakpoint, String model) {
        if (content == null) {
            return null;
        }
        if (promptCacheSupported && breakpoint && supportsCacheBreakpoints(model)) {
            Map<String, Object> textBlock = new LinkedHashMap<>();
            textBlock.put("type", "text");
            textBlock.put("text", content);
            textBlock.put("prompt_cache_breakpoint", Map.of("mode", "explicit"));
            return List.of(textBlock);
        }
        return content;
    }

    private boolean supportsCacheBreakpoints(String model) {
        if (model == null) {
            return false;
        }
        String normalized = model.toLowerCase(Locale.ROOT);
        return normalized.startsWith("gpt-5.6");
    }

    private static String normalizeBaseUrl(String configuredBaseUrl) {
        if (configuredBaseUrl == null || configuredBaseUrl.isBlank()) {
            return "https://api.openai.com";
        }
        String baseUrl = configuredBaseUrl.trim();
        while (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        return baseUrl;
    }

    private static boolean isReasoningModel(String model) {
        if (model == null) {
            return false;
        }
        String normalized = model.toLowerCase(Locale.ROOT);
        return normalized.contains("reasoner") || normalized.contains("deepseek-r1");
    }

    private String requireSuccessfulResponse(ClientHttpResponse response) throws IOException {
        String body = readResponseBody(response);
        if (response.getStatusCode().isError()) {
            throw new IllegalStateException(formatHttpError(response.getStatusCode().value(), body));
        }
        return body;
    }

    private String readResponseBody(ClientHttpResponse response) throws IOException {
        if (response.getBody() == null) {
            return "";
        }
        return StreamUtils.copyToString(response.getBody(), StandardCharsets.UTF_8);
    }

    private String formatHttpError(int status, String body) {
        String detail = body == null ? "" : body.trim();
        if (detail.length() > 4000) {
            detail = detail.substring(0, 4000) + "...";
        }
        return "LLM API returned HTTP " + status
                + (detail.isEmpty() ? "" : ": " + detail);
    }

    private String toJsonSafe(Map<String, Object> body) {
        if (body == null) {
            return "null";
        }
        try {
            return objectMapper.writeValueAsString(body);
        } catch (JsonProcessingException e) {
            return String.valueOf(body);
        }
    }

    @SuppressWarnings("unchecked")
    private LlmResponse parseResponse(String responseBody) {
        try {
            Map<String, Object> response = objectMapper.readValue(responseBody, Map.class);
            List<Map<String, Object>> choices = (List<Map<String, Object>>) response.get("choices");

            if (choices != null && !choices.isEmpty()) {
                Map<String, Object> choice = choices.get(0);
                Map<String, Object> message = (Map<String, Object>) choice.get("message");
                String content = message != null ? (String) message.get("content") : null;
                String finishReason = (String) choice.get("finish_reason");

                // Parse tool_calls from the message
                List<LlmResponse.ToolCall> toolCalls = null;
                if (message != null && message.containsKey("tool_calls")) {
                    List<Map<String, Object>> rawToolCalls = (List<Map<String, Object>>) message.get("tool_calls");
                    if (rawToolCalls != null) {
                        toolCalls = new ArrayList<>();
                        for (Map<String, Object> tc : rawToolCalls) {
                            Map<String, Object> function = (Map<String, Object>) tc.get("function");
                            toolCalls.add(LlmResponse.ToolCall.builder()
                                    .id((String) tc.get("id"))
                                    .name(function != null ? (String) function.get("name") : "")
                                    .arguments(function != null ? (String) function.get("arguments") : "{}")
                                    .build());
                        }
                    }
                }

                Map<String, Object> usage = (Map<String, Object>) response.get("usage");
                Map<String, Object> promptDetails = usage != null
                        ? (Map<String, Object>) usage.get("prompt_tokens_details")
                        : null;
                long cachedTokens = promptDetails != null
                        && promptDetails.get("cached_tokens") != null
                        ? ((Number) promptDetails.get("cached_tokens")).longValue()
                        : 0;
                long cacheWriteTokens = promptDetails != null
                        && promptDetails.get("cache_write_tokens") != null
                        ? ((Number) promptDetails.get("cache_write_tokens")).longValue()
                        : 0;
                LlmResponse.TokenUsage tokenUsage = LlmResponse.TokenUsage.builder()
                        .promptTokens(usage != null ? ((Number) usage.get("prompt_tokens")).longValue() : 0)
                        .completionTokens(usage != null ? ((Number) usage.get("completion_tokens")).longValue() : 0)
                        .totalTokens(usage != null ? ((Number) usage.get("total_tokens")).longValue() : 0)
                        .cachedTokens(cachedTokens)
                        .cacheWriteTokens(cacheWriteTokens)
                        .build();

                if (cachedTokens > 0 || cacheWriteTokens > 0) {
                    log.info("OpenAI cache: model={}, cached={}, cacheWrite={}",
                            bodyModel(response), cachedTokens, cacheWriteTokens);
                }

                return LlmResponse.builder()
                        .content(content)
                        .model((String) response.get("model"))
                        .finishReason(finishReason)
                        .tokenUsage(tokenUsage)
                        .success(true)
                        .toolCalls(toolCalls)
                        .build();
            }

            return LlmResponse.error("No choices in response");
        } catch (JsonProcessingException e) {
            log.error("Failed to parse OpenAI response", e);
            return LlmResponse.error("Failed to parse response: " + e.getMessage());
        }
    }

    private String bodyModel(Map<String, Object> response) {
        Object model = response.get("model");
        return model != null ? String.valueOf(model) : getModelName();
    }
}
