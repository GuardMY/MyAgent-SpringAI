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

/**
 * OpenAI兼容接口客户端
 * 支持所有兼容OpenAI API的模型 (OpenAI / DeepSeek / 硅基流动 等)
 */
@Slf4j
public class OpenAiLlmClient extends BaseLlmClient {

    private final LlmConfig.ProviderConfig config;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public OpenAiLlmClient(LlmConfig.ProviderConfig config, RestClient.Builder restClientBuilder) {
        this.config = config;
        this.objectMapper = new ObjectMapper();
        String baseUrl = config != null ? config.getBaseUrl() : "https://api.openai.com";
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
            Map<String, Object> requestBody = buildRequestBody(param, false);
            String response = restClient.post()
                    .uri("/v1/chat/completions")
                    .body(requestBody)
                    .retrieve()
                    .body(String.class);
            return parseResponse(response);
        } catch (Exception e) {
            log.error("OpenAI sync chat error", e);
            return LlmResponse.error(e.getMessage());
        }
    }

    @Override
    public Flux<String> chatStream(LlmParam param) {
        // 流式返回通过SSE实现，这里创建参数使stream=true
        LlmParam streamParam = LlmParam.builder()
                .model(param.getModel())
                .temperature(param.getTemperature())
                .topP(param.getTopP())
                .maxTokens(param.getMaxTokens())
                .systemPrompt(param.getSystemPrompt())
                .messages(param.getMessages())
                .stream(true)
                .build();

        return Flux.create(sink -> {
            try {
                Map<String, Object> requestBody = buildRequestBody(streamParam, true);
                restClient.post()
                        .uri("/v1/chat/completions")
                        .body(requestBody)
                        .retrieve()
                        .body(String.class); // SSE流简化处理

                // 简化：流式返回时，先调用同步获取完整响应再逐段发送
                LlmResponse response = chatSync(LlmParam.builder()
                        .model(param.getModel())
                        .temperature(param.getTemperature())
                        .systemPrompt(param.getSystemPrompt())
                        .messages(param.getMessages())
                        .maxTokens(param.getMaxTokens())
                        .stream(false)
                        .build());

                if (response.isSuccess() && response.getContent() != null) {
                    // 模拟流式输出：按句子拆分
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
    protected boolean doHealthCheck() {
        try {
            // 简单健康检查：发送最小请求验证API可达
            Map<String, Object> body = new HashMap<>();
            body.put("model", getModelName());
            body.put("messages", List.of(Map.of("role", "user", "content", "ping")));
            body.put("max_tokens", 1);

            restClient.post()
                    .uri("/v1/chat/completions")
                    .body(body)
                    .retrieve()
                    .body(String.class);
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
        body.put("temperature", param.getTemperature());
        body.put("top_p", param.getTopP());
        body.put("max_tokens", param.getMaxTokens());
        body.put("stream", stream);

        List<Map<String, Object>> messages = new ArrayList<>();

        // System prompt
        if (param.getSystemPrompt() != null && !param.getSystemPrompt().isBlank()) {
            Map<String, Object> sysMsg = new HashMap<>();
            sysMsg.put("role", "system");
            sysMsg.put("content", param.getSystemPrompt());
            messages.add(sysMsg);
        }

        // History messages — support both String and Object values (for tool calls)
        if (param.getMessages() != null) {
            for (Map<String, String> msg : param.getMessages()) {
                Map<String, Object> msgObj = new HashMap<>();
                msgObj.put("role", msg.get("role"));

                // Handle tool messages with tool_call_id
                if ("tool".equals(msg.get("role")) && msg.containsKey("tool_call_id")) {
                    msgObj.put("tool_call_id", msg.get("tool_call_id"));
                    msgObj.put("content", msg.get("content"));
                }
                // Handle assistant messages with tool_calls
                else if ("assistant".equals(msg.get("role")) && msg.containsKey("tool_calls")) {
                    msgObj.put("content", msg.getOrDefault("content", null));
                    // tool_calls are stored as JSON string, parse it
                    try {
                        Object toolCallsParsed = objectMapper.readValue(msg.get("tool_calls"), List.class);
                        msgObj.put("tool_calls", toolCallsParsed);
                    } catch (Exception e) {
                        msgObj.put("content", msg.get("content"));
                    }
                } else {
                    msgObj.put("content", msg.get("content"));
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
                LlmResponse.TokenUsage tokenUsage = LlmResponse.TokenUsage.builder()
                        .promptTokens(usage != null ? ((Number) usage.get("prompt_tokens")).longValue() : 0)
                        .completionTokens(usage != null ? ((Number) usage.get("completion_tokens")).longValue() : 0)
                        .totalTokens(usage != null ? ((Number) usage.get("total_tokens")).longValue() : 0)
                        .build();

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
}
