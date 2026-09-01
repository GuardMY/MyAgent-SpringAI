package com.myagent.core.llm.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.config.LlmConfig;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.StreamUtils;
import org.springframework.web.client.RestClient;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * OpenAI兼容接口客户端
 * 支持所有兼容OpenAI API的模型 (OpenAI / DeepSeek / 硅基流动 等)
 */
@Slf4j
public class OpenAiLlmClient extends BaseLlmClient {

    /** 推理内容前缀标记（前端按此前缀展示思考过程，AgentService 按此前缀过滤不入记忆） */
    public static final String THINKING_PREFIX = "[思考] ";

    /** LLM 调用日志中 JSON 输出的最大长度，超出部分截断，避免刷屏 */
    private static final int MAX_LOG_JSON_LENGTH = 8000;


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
            log.info("""
                            LLM request start
                            mode : sync
                            model: {}
                            input:
                            {}
                            """,
                    requestBody.get("model"), toJsonSafe(requestBody));
            String responseBody = restClient.post()
                    .uri(completionsUri)
                    .body(requestBody)
                    .exchange((request, response) -> requireSuccessfulResponse(response));
            LlmResponse response = parseResponse(responseBody);
            log.info("""
                            LLM response end
                            mode       : sync
                            model      : {}
                            durationMs : {}ms
                            output:
                            {}
                            usage      : {}
                            """,
                    response.getModel() != null ? response.getModel() : requestBody.get("model"),
                    System.currentTimeMillis() - startedAt,
                    toJsonSafe(responseBody),
                    toJsonSafe(response.getTokenUsage()));
            return response;
        } catch (Exception e) {
            if (isInterrupted(e)) {
                Thread.currentThread().interrupt();
                log.warn("LLM sync request cancelled/interrupted: model={}",
                        requestBody != null ? requestBody.get("model") : null);
                return LlmResponse.error("LLM request interrupted");
            }
            log.error("""
                            LLM response error: mode=sync
                            request:
                            {}
                            """,
                    toJsonSafe(requestBody), e);
            return LlmResponse.error(e.getMessage());
        }
    }

    @Override
    public Flux<String> chatStream(LlmParam param) {
        return chatStream(param, usage -> { });
    }

    /**
     * 流式接口：仅供最终回答轮调用，底层复用同步调用，不再手写 SSE 解析。
     * 推理内容以 [思考] 前缀分片发出，正文作为完整分片一次发出（前端按需渲染）。
     */
    @Override
    public Flux<String> chatStream(LlmParam param, Consumer<LlmResponse.TokenUsage> usageSink) {
        return Flux.defer(() -> {
            LlmResponse response = chatSync(param);
            if (response == null || !response.isSuccess()) {
                return Flux.error(new RuntimeException(
                        response != null ? response.getErrorMessage() : "LLM request failed"));
            }
            if (usageSink != null && response.getTokenUsage() != null) {
                usageSink.accept(response.getTokenUsage());
            }
            List<String> chunks = new ArrayList<>();
            if (response.getReasoningContent() != null && !response.getReasoningContent().isBlank()) {
                chunks.add(THINKING_PREFIX + response.getReasoningContent());
            }
            if (response.getContent() != null && !response.getContent().isEmpty()) {
                chunks.add(response.getContent());
            }
            return Flux.fromIterable(chunks);
        });
    }

    private boolean isInterrupted(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof InterruptedException) {
                return true;
            }
            current = current.getCause();
        }
        return Thread.currentThread().isInterrupted();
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

    /**
     * 将对象格式化为便于日志查看的 JSON（换行 + 缩进）。
     * 传入 JSON 字符串时先解析再美化；非 JSON 字符串原样返回；超长自动截断。
     */
    private String toJsonSafe(Object value) {
        if (value == null) {
            return "null";
        }
        try {
            Object target = value;
            if (value instanceof String s && !s.isBlank()
                    && (s.startsWith("{") || s.startsWith("["))) {
                try {
                    target = objectMapper.readValue(s, Object.class);
                } catch (JsonProcessingException e) {
                    // 非法 JSON 原样返回，避免日志内容丢失
                    return s;
                }
            }
            String json = objectMapper.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(target);
            if (json.length() > MAX_LOG_JSON_LENGTH) {
                return json.substring(0, MAX_LOG_JSON_LENGTH)
                        + "\n... (truncated, total " + json.length() + " chars)";
            }
            return json;
        } catch (JsonProcessingException e) {
            return String.valueOf(value);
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
                // DeepSeek-R1 等推理模型的同步响应可能携带 reasoning_content
                String reasoningContent = message != null ? (String) message.get("reasoning_content") : null;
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
                        .reasoningContent(reasoningContent)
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
