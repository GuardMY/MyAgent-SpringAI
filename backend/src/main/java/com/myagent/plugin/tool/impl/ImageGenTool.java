package com.myagent.plugin.tool.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.config.ImageGenConfig;
import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

/**
 * AI 图片生成工具 — 对标 ChatGPT DALL·E / Gemini Imagen / 文心一言图片生成
 *
 * 支持 OpenAI DALL·E 和阿里云 DashScope (通义万相) 两种后端。
 */
@Slf4j
@Component
public class ImageGenTool implements ToolExecutor {

    private final ImageGenConfig config;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    private static final String NAME = "image_gen";

    public ImageGenTool(ImageGenConfig config) {
        this.config = config;
        this.restTemplate = new RestTemplate();
        this.objectMapper = new ObjectMapper();
    }

    @Override
    public ToolResult execute(Map<String, Object> parameters) {
        long start = System.currentTimeMillis();
        String prompt = (String) parameters.getOrDefault("prompt", "");
        String size = (String) parameters.getOrDefault("size", config.getDefaultSize());
        String quality = (String) parameters.getOrDefault("quality", config.getDefaultQuality());

        if (prompt.isBlank()) {
            return ToolResult.fail("图片描述不能为空", System.currentTimeMillis() - start);
        }

        try {
            String imageUrl = switch (config.getProvider().toLowerCase()) {
                case "openai" -> generateWithOpenAI(prompt, size, quality);
                case "dashscope" -> generateWithDashScope(prompt, size);
                default -> throw new IllegalArgumentException("Unknown provider: " + config.getProvider());
            };

            long duration = System.currentTimeMillis() - start;
            log.info("Image generated: provider={}, prompt='{}', duration={}ms",
                    config.getProvider(), prompt.substring(0, Math.min(50, prompt.length())), duration);

            return ToolResult.ok("✅ 图片已生成\n" +
                    "- 提供商: " + config.getProvider() + "\n" +
                    "- 模型: " + config.getModel() + "\n" +
                    "- 尺寸: " + size + "\n" +
                    "- 提示词: " + prompt + "\n" +
                    "- 图片URL: " + imageUrl, duration);

        } catch (Exception e) {
            log.error("Image generation failed: prompt='{}'", prompt, e);
            return ToolResult.fail("图片生成失败: " + e.getMessage(),
                    System.currentTimeMillis() - start);
        }
    }

    /**
     * OpenAI DALL·E API — 对标 ChatGPT 原生图片生成
     */
    private String generateWithOpenAI(String prompt, String size, String quality) throws Exception {
        String apiKey = config.getApiKey();
        if (apiKey.isBlank()) {
            // 回退到系统环境变量
            apiKey = System.getenv("OPENAI_API_KEY");
            if (apiKey == null || apiKey.isBlank()) {
                throw new IllegalStateException("OpenAI API Key 未配置");
            }
        }

        Map<String, Object> requestBody = Map.of(
                "model", config.getModel(),
                "prompt", prompt,
                "n", config.getN(),
                "size", size,
                "quality", quality
        );

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(apiKey);

        HttpEntity<String> entity = new HttpEntity<>(objectMapper.writeValueAsString(requestBody), headers);
        ResponseEntity<JsonNode> response = restTemplate.postForEntity(
                config.getBaseUrl(), entity, JsonNode.class);

        if (response.getBody() != null && response.getBody().has("data")) {
            JsonNode data = response.getBody().get("data");
            if (data.isArray() && data.size() > 0) {
                return data.get(0).path("url").asText("无URL");
            }
        }
        throw new RuntimeException("DALL·E API 返回格式异常");
    }

    /**
     * 阿里云 DashScope (通义万相) API
     */
    private String generateWithDashScope(String prompt, String size) throws Exception {
        String apiKey = config.getApiKey();
        if (apiKey.isBlank()) {
            apiKey = System.getenv("DASHSCOPE_API_KEY");
        }

        Map<String, Object> requestBody = Map.of(
                "model", "wan2.1-t2i-turbo",
                "input", Map.of("prompt", prompt),
                "parameters", Map.of(
                        "size", size,
                        "n", config.getN()
                )
        );

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Authorization", "Bearer " + apiKey);

        HttpEntity<String> entity = new HttpEntity<>(objectMapper.writeValueAsString(requestBody), headers);
        ResponseEntity<JsonNode> response = restTemplate.postForEntity(
                "https://dashscope.aliyuncs.com/api/v1/services/aigc/multimodal-generation/generation",
                entity, JsonNode.class);

        if (response.getBody() != null && response.getBody().has("output")) {
            JsonNode output = response.getBody().get("output");
            if (output.has("results") && output.get("results").isArray()
                    && output.get("results").size() > 0) {
                return output.get("results").get(0).path("url").asText("无URL");
            }
        }
        throw new RuntimeException("DashScope API 返回格式异常");
    }

    @Override
    public ValidationResult validate(Map<String, Object> parameters) {
        String prompt = (String) parameters.getOrDefault("prompt", "");
        if (prompt.isBlank()) {
            return ValidationResult.fail("参数 prompt (图片描述) 不能为空");
        }
        if (prompt.length() > 4000) {
            return ValidationResult.fail("提示词过长 (最多4000字符)");
        }
        String size = (String) parameters.getOrDefault("size", "1024x1024");
        if (!List.of("1024x1024", "1792x1024", "1024x1792").contains(size)) {
            return ValidationResult.fail("不支持的尺寸: " + size + " (支持: 1024x1024, 1792x1024, 1024x1792)");
        }
        return ValidationResult.ok();
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description("""
                        AI 图片生成工具：根据文本描述生成图片。
                        支持 DALL·E 3 和通义万相两种模型。
                        适用于：
                        - 根据描述生成插图、海报
                        - 可视化创意概念
                        - 为文档/PPT 生成配图
                        返回生成的图片URL。""")
                .parametersSchema(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "prompt", Map.of("type", "string", "description", "图片描述/提示词，越详细越好，建议包含风格、构图、色彩等描述"),
                                "size", Map.of("type", "string", "description", "图片尺寸", "enum", List.of("1024x1024", "1792x1024", "1024x1792")),
                                "quality", Map.of("type", "string", "description", "图片质量: standard 或 hd", "enum", List.of("standard", "hd"))
                        ),
                        "required", List.of("prompt")
                ))
                .category("api")
                .requireAuth(true)
                .requiresApproval(true)
                .enabled(false)
                .timeout(config.getTimeout())
                .build();
    }

    @Override
    public String getName() {
        return NAME;
    }
}
