package com.myagent.core.llm.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.config.LlmConfig;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import reactor.core.publisher.Flux;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 阿里云百炼 DashScope 客户端
 * DashScope支持OpenAI兼容接口模式
 * API文档: https://help.aliyun.com/document_detail/2712195.html
 */
@Slf4j
public class DashScopeLlmClient extends BaseLlmClient {

    private final LlmConfig.ProviderConfig config;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public DashScopeLlmClient(LlmConfig.ProviderConfig config, RestClient.Builder restClientBuilder) {
        this.config = config;
        this.objectMapper = new ObjectMapper();
        String baseUrl = config != null ? config.getBaseUrl() : "https://dashscope.aliyuncs.com/compatible-mode/v1";
        String apiKey = config != null ? config.getApiKey() : "";

        this.restClient = restClientBuilder
                .baseUrl(baseUrl)
                .defaultHeader("Authorization", "Bearer " + apiKey)
                .defaultHeader("Content-Type", "application/json")
                .build();
    }

    @Override
    public LlmResponse chatSync(LlmParam param) {
        try {
            Map<String, Object> requestBody = buildRequestBody(param);
            String response = restClient.post()
                    .uri("/chat/completions")
                    .body(requestBody)
                    .retrieve()
                    .body(String.class);
            return parseResponse(response);
        } catch (Exception e) {
            log.error("DashScope sync chat error", e);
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
            try {
                Map<String, Object> requestBody = buildRequestBody(param);
                requestBody.put("stream", true);
                // OpenAI 兼容协议默认不返回流式 usage，需显式开启
                requestBody.put("stream_options", Map.of("include_usage", true));
                log.info("DashScope stream request: model={}", requestBody.get("model"));

                restClient.post()
                        .uri("/chat/completions")
                        .body(requestBody)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .exchange((clientRequest, clientResponse) -> {
                            try (BufferedReader reader = new BufferedReader(
                                    new InputStreamReader(clientResponse.getBody(), StandardCharsets.UTF_8))) {
                                String line;
                                while ((line = reader.readLine()) != null) {
                                    if (line.startsWith("data: ")) {
                                        String data = line.substring(6).trim();
                                        if ("[DONE]".equals(data)) {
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
                                                    if (content != null && !content.isEmpty()) {
                                                        sink.next(content);
                                                    }
                                                }
                                            }
                                            // DashScope OpenAI 兼容模式的流式末块通常会带 usage
                                            Map<String, Object> usage = (Map<String, Object>) chunk.get("usage");
                                            if (usage != null && !usage.isEmpty() && usageSink != null) {
                                                usageSink.accept(parseStreamUsage(usage));
                                            }
                                        } catch (Exception e) {
                                            log.debug("Skip unparseable SSE chunk");
                                        }
                                    }
                                }
                            } catch (Exception e) {
                                log.error("Error reading DashScope SSE stream", e);
                                sink.error(e);
                            }
                            sink.complete();
                            return null;
                        });
            } catch (Exception e) {
                log.error("DashScope stream chat error", e);
                sink.error(e);
            }
        });
    }

    @Override
    protected boolean doHealthCheck() {
        try {
            Map<String, Object> body = new HashMap<>();
            body.put("model", getModelName());
            body.put("messages", List.of(Map.of("role", "user", "content", "ping")));
            body.put("max_tokens", 1);

            restClient.post()
                    .uri("/chat/completions")
                    .body(body)
                    .retrieve()
                    .body(String.class);
            return true;
        } catch (Exception e) {
            log.warn("DashScope health check failed: {}", e.getMessage());
            return false;
        }
    }

    @Override
    public void refreshConfig() {
        log.info("DashScope client config refreshed");
    }

    @Override
    public String getModelName() {
        return config != null ? config.getModel() : "qwen-plus";
    }

    @Override
    public String getProviderName() {
        return "dashscope";
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> buildRequestBody(LlmParam param) {
        Map<String, Object> body = new HashMap<>();
        body.put("model", param.getModel() != null ? param.getModel() : getModelName());
        body.put("temperature", param.getTemperature());
        body.put("top_p", param.getTopP());
        body.put("max_tokens", param.getMaxTokens());

        List<Map<String, String>> messages = new ArrayList<>();

        if (param.getSystemPrompt() != null && !param.getSystemPrompt().isBlank()) {
            messages.add(Map.of("role", "system", "content", param.getSystemPrompt()));
        }

        if (param.getMessages() != null) {
            for (Map<String, String> msg : param.getMessages()) {
                messages.add(sanitizeMessage(msg));
            }
        }

        body.put("messages", messages);
        return body;
    }

    /** 只保留协议字段，避免 cache_breakpoint/result_id 等内部标记泄漏到请求体 */
    private Map<String, String> sanitizeMessage(Map<String, String> msg) {
        Map<String, String> clean = new LinkedHashMap<>();
        if (msg.get("role") != null) {
            clean.put("role", msg.get("role"));
        }
        if (msg.containsKey("tool_call_id")) {
            clean.put("tool_call_id", msg.get("tool_call_id"));
        }
        if (msg.containsKey("name")) {
            clean.put("name", msg.get("name"));
        }
        if (msg.containsKey("content")) {
            clean.put("content", msg.get("content"));
        }
        if (msg.containsKey("tool_calls")) {
            clean.put("tool_calls", msg.get("tool_calls"));
        }
        return clean;
    }

    @SuppressWarnings("unchecked")
    private LlmResponse parseResponse(String responseBody) {
        try {
            Map<String, Object> response = objectMapper.readValue(responseBody, Map.class);
            List<Map<String, Object>> choices = (List<Map<String, Object>>) response.get("choices");

            if (choices != null && !choices.isEmpty()) {
                Map<String, Object> choice = choices.get(0);
                Map<String, Object> message = (Map<String, Object>) choice.get("message");
                String content = message != null ? (String) message.get("content") : "";

                Map<String, Object> usage = (Map<String, Object>) response.get("usage");
                LlmResponse.TokenUsage tokenUsage = LlmResponse.TokenUsage.builder()
                        .promptTokens(usage != null ? ((Number) usage.get("prompt_tokens")).longValue() : 0)
                        .completionTokens(usage != null ? ((Number) usage.get("completion_tokens")).longValue() : 0)
                        .totalTokens(usage != null ? ((Number) usage.get("total_tokens")).longValue() : 0)
                        .build();

                return LlmResponse.builder()
                        .content(content)
                        .model((String) response.get("model"))
                        .finishReason((String) choice.get("finish_reason"))
                        .tokenUsage(tokenUsage)
                        .success(true)
                        .build();
            }

            return LlmResponse.error("No choices in DashScope response");
        } catch (JsonProcessingException e) {
            log.error("Failed to parse DashScope response", e);
            return LlmResponse.error("Failed to parse response: " + e.getMessage());
        }
    }

    /** 解析流式末块的 usage（OpenAI 兼容格式） */
    private LlmResponse.TokenUsage parseStreamUsage(Map<String, Object> usage) {
        return LlmResponse.TokenUsage.builder()
                .promptTokens(usage.get("prompt_tokens") != null
                        ? ((Number) usage.get("prompt_tokens")).longValue() : 0)
                .completionTokens(usage.get("completion_tokens") != null
                        ? ((Number) usage.get("completion_tokens")).longValue() : 0)
                .totalTokens(usage.get("total_tokens") != null
                        ? ((Number) usage.get("total_tokens")).longValue() : 0)
                .build();
    }
}
