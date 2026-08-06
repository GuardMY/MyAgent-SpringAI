package com.myagent.plugin.tool.impl;

import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 邮件发送工具 — 对标 ChatGPT GPTs Actions / Copilot Outlook 集成
 *
 * 支持纯文本和 HTML 两种格式，自动使用 Spring Boot Mail 配置。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnBean(JavaMailSender.class)
public class SendEmailTool implements ToolExecutor {

    private final JavaMailSender mailSender;

    private static final String NAME = "send_email";

    @Override
    public ToolResult execute(Map<String, Object> parameters) {
        long start = System.currentTimeMillis();
        String to = (String) parameters.getOrDefault("to", "");
        String subject = (String) parameters.getOrDefault("subject", "");
        String content = (String) parameters.getOrDefault("content", "");
        boolean isHtml = Boolean.TRUE.equals(parameters.get("html"));

        if (to.isBlank()) {
            return ToolResult.fail("收件人不能为空", System.currentTimeMillis() - start);
        }
        if (subject.isBlank()) {
            return ToolResult.fail("邮件主题不能为空", System.currentTimeMillis() - start);
        }

        try {
            if (isHtml) {
                sendHtmlEmail(to, subject, content);
            } else {
                sendPlainEmail(to, subject, content);
            }
            long duration = System.currentTimeMillis() - start;
            log.info("Email sent: to={}, subject='{}', duration={}ms", to, subject, duration);
            return ToolResult.ok("邮件已成功发送至 " + to, duration);
        } catch (Exception e) {
            log.error("Failed to send email to: {}", to, e);
            return ToolResult.fail("邮件发送失败: " + e.getMessage(),
                    System.currentTimeMillis() - start);
        }
    }

    private void sendPlainEmail(String to, String subject, String content) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setTo(to);
        message.setSubject(subject);
        message.setText(content);
        mailSender.send(message);
    }

    private void sendHtmlEmail(String to, String subject, String html) throws MessagingException {
        MimeMessage message = mailSender.createMimeMessage();
        MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
        helper.setTo(to);
        helper.setSubject(subject);
        helper.setText(html, true);
        mailSender.send(message);
    }

    @Override
    public ValidationResult validate(Map<String, Object> parameters) {
        String to = (String) parameters.getOrDefault("to", "");
        if (to.isBlank()) {
            return ValidationResult.fail("参数 to (收件人) 不能为空");
        }
        if (!to.contains("@")) {
            return ValidationResult.fail("收件人邮箱格式无效");
        }
        return ValidationResult.ok();
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description("""
                        邮件发送工具：代用户发送电子邮件。
                        适用于：
                        - 发送会议纪要、报告摘要
                        - 发送系统通知和告警
                        - 代用户起草并发送商务邮件
                        支持纯文本和HTML格式。""")
                .parametersSchema(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "to", Map.of("type", "string", "description", "收件人邮箱地址"),
                                "subject", Map.of("type", "string", "description", "邮件主题"),
                                "content", Map.of("type", "string", "description", "邮件正文内容"),
                                "html", Map.of("type", "boolean", "description", "是否使用HTML格式，默认false")
                        ),
                        "required", List.of("to", "subject", "content")
                ))
                .category("api")
                .requireAuth(true)
                .requiresApproval(true)
                .enabled(true)
                .timeout(30000)
                .build();
    }

    @Override
    public String getName() {
        return NAME;
    }
}
