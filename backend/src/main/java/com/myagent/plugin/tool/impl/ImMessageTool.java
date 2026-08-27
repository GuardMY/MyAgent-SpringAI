package com.myagent.plugin.tool.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

/**
 * IM 消息推送工具 — 对标 Coze 企微/飞书/钉钉机器人 / Slack AI 集成
 *
 * 通过 Webhook 方式向 Slack、钉钉、飞书、企业微信发送消息。
 * 使用各平台 Incoming Webhook 标准格式。
 */
@Slf4j
@Component
public class ImMessageTool implements ToolExecutor {

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    private static final String NAME = "im_message";

    public ImMessageTool() {
        this.restTemplate = new RestTemplate();
        this.objectMapper = new ObjectMapper();
    }

    @Override
    public ToolResult execute(Map<String, Object> parameters) {
        long start = System.currentTimeMillis();
        String platform = (String) parameters.getOrDefault("platform", "slack");
        String webhookUrl = (String) parameters.getOrDefault("webhook_url", "");
        String message = (String) parameters.getOrDefault("message", "");
        String title = (String) parameters.getOrDefault("title", "");

        if (webhookUrl.isBlank()) {
            return ToolResult.fail("Webhook URL 不能为空", System.currentTimeMillis() - start);
        }
        if (message.isBlank()) {
            return ToolResult.fail("消息内容不能为空", System.currentTimeMillis() - start);
        }

        try {
            String payload = buildPayload(platform, message, title);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            HttpEntity<String> entity = new HttpEntity<>(payload, headers);

            ResponseEntity<String> response = restTemplate.postForEntity(webhookUrl, entity, String.class);

            long duration = System.currentTimeMillis() - start;
            String status = response.getStatusCode().is2xxSuccessful() ? "成功" : "失败";
            log.info("IM message sent: platform={}, status={}, duration={}ms",
                    platform, response.getStatusCode().value(), duration);
            return ToolResult.ok("消息已" + status + "发送至 " + platform,
                    duration);

        } catch (Exception e) {
            log.error("IM message failed: platform={}", platform, e);
            return ToolResult.fail("消息发送失败: " + e.getMessage(),
                    System.currentTimeMillis() - start);
        }
    }

    /**
     * 根据不同平台构建消息载荷
     */
    private String buildPayload(String platform, String message, String title) throws Exception {
        return switch (platform.toLowerCase()) {
            case "slack" -> objectMapper.writeValueAsString(Map.of(
                    "text", title.isEmpty() ? message : "*" + title + "*\n" + message
            ));
            case "dingtalk" -> objectMapper.writeValueAsString(Map.of(
                    "msgtype", "markdown",
                    "markdown", Map.of(
                            "title", title.isEmpty() ? "消息通知" : title,
                            "text", "### " + (title.isEmpty() ? "消息通知" : title) + "\n" + message
                    )
            ));
            case "feishu" -> objectMapper.writeValueAsString(Map.of(
                    "msg_type", "text",
                    "content", Map.of("text", title.isEmpty() ? message : title + "\n" + message)
            ));
            case "wecom" -> objectMapper.writeValueAsString(Map.of(
                    "msgtype", "markdown",
                    "markdown", Map.of("content", title.isEmpty() ? message : "## " + title + "\n" + message)
            ));
            default -> objectMapper.writeValueAsString(Map.of("text", message));
        };
    }

    @Override
    public ValidationResult validate(Map<String, Object> parameters) {
        String webhookUrl = (String) parameters.getOrDefault("webhook_url", "");
        if (webhookUrl.isBlank()) {
            return ValidationResult.fail("参数 webhook_url 不能为空");
        }
        if (!webhookUrl.startsWith("http")) {
            return ValidationResult.fail("webhook_url 必须以 http(s):// 开头");
        }
        String platform = (String) parameters.getOrDefault("platform", "slack");
        if (!List.of("slack", "dingtalk", "feishu", "wecom", "generic").contains(platform)) {
            return ValidationResult.fail("不支持的平台: " + platform + " (支持 slack/dingtalk/feishu/wecom/generic)");
        }
        return ValidationResult.ok();
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description("""
                        IM消息推送工具：向 Slack / 钉钉 / 飞书 / 企业微信 发送消息通知。
                        适用于：
                        - 任务完成后发送通知
                        - 定时报告推送到群聊
                        - 告警信息即时推送
                        通过各平台的 Incoming Webhook 发送。""")
                .parametersSchema(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "platform", Map.of("type", "string", "description", "平台类型", "enum", List.of("slack", "dingtalk", "feishu", "wecom", "generic")),
                                "webhook_url", Map.of("type", "string", "description", "IM 平台的 Incoming Webhook URL"),
                                "title", Map.of("type", "string", "description", "消息标题 (可选)"),
                                "message", Map.of("type", "string", "description", "消息正文内容")
                        ),
                        "required", List.of("platform", "webhook_url", "message")
                ))
                .category("api")
                .requireAuth(true)
                .requiresApproval(true)
                .enabled(false)
                .timeout(15000)
                .build();
    }

    @Override
    public String getName() {
        return NAME;
    }
}
