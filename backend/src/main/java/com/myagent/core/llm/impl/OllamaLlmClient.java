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
 * Ollama本地模型客户端
 * Ollama API: https://github.com/ollama/ollama/blob/main/docs/api.md
 */
@Slf4j
public class OllamaLlmClient extends BaseLlmClient {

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
    public Flux<String> chatStream(LlmParam param) {
        return chatStream(param, usage -> { });
    }

    @Override
    public Flux<String> chatStream(LlmParam param, Consumer<LlmResponse.TokenUsage> usageSink) {
        return Flux.create(sink -> {
            try {
                Map<String, Object> requestBody = buildRequestBody(param, true);
                log.info("Ollama stream request: model={}", requestBody.get("model"));

                restClient.post()
                        .uri("/api/chat")
                        .body(requestBody)
                        .accept(MediaType.APPLICATION_NDJSON)
                        .exchange((clientRequest, clientResponse) -> {
                            try (BufferedReader reader = new BufferedReader(
                                    new InputStreamReader(clientResponse.getBody(), StandardCharsets.UTF_8))) {
                                String line;
                                while ((line = reader.readLine()) != null) {
                                    if (line.isBlank()) continue;
                                    try {
                                        @SuppressWarnings("unchecked")
                                        Map<String, Object> chunk = objectMapper.readValue(line, Map.class);
                                        // Ollama 流式：每行一个完整 JSON，message.content 是增量文本
                                        @SuppressWarnings("unchecked")
                                        Map<String, Object> message =
                                                (Map<String, Object>) chunk.get("message");
                                        if (message != null) {
                                            String content = (String) message.get("content");
                                            if (content != null && !content.isEmpty()) {
                                                sink.next(content);
                                            }
                                        }
                                        // done=true 表示流式结束
                                        Boolean done = (Boolean) chunk.get("done");
                                        if (Boolean.TRUE.equals(done)) {
                                            if (usageSink != null) {
                                                usageSink.accept(parseStreamUsage(chunk));
                                            }
                                            log.debug("Ollama stream finished (done=true)");
                                            break;
                                        }
                                    } catch (Exception e) {
                                        log.debug("Skip unparseable Ollama chunk: {}",
                                                line.length() > 80 ? line.substring(0, 80) + "..." : line);
                                    }
                                }
                            } catch (Exception e) {
                                log.error("Error reading Ollama stream", e);
                                sink.error(e);
                            }
                            sink.complete();
                            return null;
                        });
            } catch (Exception e) {
                log.error("Ollama stream chat error", e);
                sink.error(e);
            }
        });
    }

    @Override
    protected boolean doHealthCheck() {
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

    /** 解析 Ollama 流式结束块的 token 统计 */
    private LlmResponse.TokenUsage parseStreamUsage(Map<String, Object> chunk) {
        long promptTokens = chunk.get("prompt_eval_count") != null
                ? ((Number) chunk.get("prompt_eval_count")).longValue() : 0;
        long completionTokens = chunk.get("eval_count") != null
                ? ((Number) chunk.get("eval_count")).longValue() : 0;
        return LlmResponse.TokenUsage.builder()
                .promptTokens(promptTokens)
                .completionTokens(completionTokens)
                .totalTokens(promptTokens + completionTokens)
                .build();
    }
}
