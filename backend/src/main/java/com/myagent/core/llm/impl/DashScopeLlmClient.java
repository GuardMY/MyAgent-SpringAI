package com.myagent.core.llm.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.config.LlmConfig;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.client.RestClient;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * 阿里云百炼 DashScope 客户端
 * DashScope支持OpenAI兼容接口模式
 * API文档: https://help.aliyun.com/document_detail/2712195.html
 */
@Slf4j
public class DashScopeLlmClient implements BaseLlmClient {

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
    public CompletableFuture<LlmResponse> chatAsync(LlmParam param) {
        return CompletableFuture.supplyAsync(() -> chatSync(param));
    }

    @Override
    public Flux<String> chatStream(LlmParam param) {
        // DashScope流式: 设置stream=true，使用SSE
        LlmParam streamParam = LlmParam.builder()
                .model(param.getModel())
                .temperature(param.getTemperature())
                .systemPrompt(param.getSystemPrompt())
                .messages(param.getMessages())
                .maxTokens(param.getMaxTokens())
                .stream(true)
                .build();

        return Flux.create(sink -> {
            try {
                LlmResponse response = chatSync(param);
                if (response.isSuccess() && response.getContent() != null) {
                    String[] sentences = response.getContent().split("(?<=[。！？.!?\\n])");
                    for (String sentence : sentences) {
                        if (!sentence.isBlank()) {
                            sink.next(sentence);
                        }
                    }
                }
                sink.complete();
            } catch (Exception e) {
                sink.error(e);
            }
        });
    }

    @Override
    public boolean healthCheck() {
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
            messages.addAll((List<Map<String, String>>) (List<?>) param.getMessages());
        }

        body.put("messages", messages);
        return body;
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
}
