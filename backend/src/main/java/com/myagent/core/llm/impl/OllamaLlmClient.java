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
 * Ollama本地模型客户端
 * Ollama API: https://github.com/ollama/ollama/blob/main/docs/api.md
 */
@Slf4j
public class OllamaLlmClient implements BaseLlmClient {

    private final LlmConfig.ProviderConfig config;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public OllamaLlmClient(LlmConfig.ProviderConfig config, RestClient.Builder restClientBuilder) {
        this.config = config;
        this.objectMapper = new ObjectMapper();
        String baseUrl = config != null ? config.getBaseUrl() : "http://localhost:11434";

        this.restClient = restClientBuilder
                .baseUrl(baseUrl)
                .defaultHeader("Content-Type", "application/json")
                .build();
    }

    @Override
    public LlmResponse chatSync(LlmParam param) {
        try {
            Map<String, Object> requestBody = buildRequestBody(param, false);
            String response = restClient.post()
                    .uri("/api/chat")
                    .body(requestBody)
                    .retrieve()
                    .body(String.class);
            return parseResponse(response);
        } catch (Exception e) {
            log.error("Ollama sync chat error", e);
            return LlmResponse.error(e.getMessage());
        }
    }

    @Override
    public CompletableFuture<LlmResponse> chatAsync(LlmParam param) {
        return CompletableFuture.supplyAsync(() -> chatSync(param));
    }

    @Override
    public Flux<String> chatStream(LlmParam param) {
        LlmParam streamParam = LlmParam.builder()
                .model(param.getModel())
                .temperature(param.getTemperature())
                .systemPrompt(param.getSystemPrompt())
                .messages(param.getMessages())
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
            String response = restClient.get()
                    .uri("/api/tags")
                    .retrieve()
                    .body(String.class);
            return response != null && !response.isBlank();
        } catch (Exception e) {
            log.warn("Ollama health check failed: {}", e.getMessage());
            return false;
        }
    }

    @Override
    public void refreshConfig() {
        log.info("Ollama client config refreshed");
    }

    @Override
    public String getModelName() {
        return config != null ? config.getModel() : "qwen2.5:7b";
    }

    @Override
    public String getProviderName() {
        return "ollama";
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> buildRequestBody(LlmParam param, boolean stream) {
        Map<String, Object> body = new HashMap<>();
        body.put("model", getModelName());
        body.put("stream", stream);

        Map<String, Object> options = new HashMap<>();
        options.put("temperature", param.getTemperature());
        options.put("top_p", param.getTopP());
        body.put("options", options);

        List<Map<String, String>> messages = new ArrayList<>();

        // Ollama uses system message as part of the messages array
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
            Map<String, Object> message = (Map<String, Object>) response.get("message");
            String content = message != null ? (String) message.get("content") : "";

            // Ollama doesn't provide token usage in the same way
            LlmResponse.TokenUsage tokenUsage = LlmResponse.TokenUsage.builder()
                    .promptTokens(response.get("prompt_eval_count") != null
                            ? ((Number) response.get("prompt_eval_count")).longValue() : 0)
                    .completionTokens(response.get("eval_count") != null
                            ? ((Number) response.get("eval_count")).longValue() : 0)
                    .totalTokens(0)
                    .build();
            tokenUsage.setTotalTokens(tokenUsage.getPromptTokens() + tokenUsage.getCompletionTokens());

            return LlmResponse.builder()
                    .content(content)
                    .model((String) response.get("model"))
                    .finishReason(response.get("done_reason") != null ? (String) response.get("done_reason") : "stop")
                    .tokenUsage(tokenUsage)
                    .success(true)
                    .build();
        } catch (JsonProcessingException e) {
            log.error("Failed to parse Ollama response", e);
            return LlmResponse.error("Failed to parse response: " + e.getMessage());
        }
    }
}
