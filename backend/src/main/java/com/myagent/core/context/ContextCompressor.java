package com.myagent.core.context;

import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import com.myagent.core.llm.LlmClientFactory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 上下文压缩器
 * 当上下文超过阈值时，调用LLM对历史对话进行摘要压缩
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ContextCompressor {

    private final LlmClientFactory llmClientFactory;

    private static final String COMPRESSION_PROMPT = """
            你是一个对话摘要助手。请将以下历史对话压缩为简洁的摘要，保留所有关键信息：
            - 用户的主要问题和需求
            - AI给出的重要结论和建议
            - 后续可能需要引用的关键信息
            - 任何重要的决策或约定

            请使用中文输出摘要，控制在200字以内。

            历史对话：
            %s

            摘要：
            """;

    /**
     * 压缩历史对话
     * @param messages 历史消息列表
     * @return 压缩后的摘要文本
     */
    public String compress(List<ContextManager.ContextMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            return "";
        }

        String history = messages.stream()
                .map(m -> m.getRole() + ": " + m.getContent())
                .collect(Collectors.joining("\n"));

        String prompt = String.format(COMPRESSION_PROMPT, history);

        try {
            BaseLlmClient client = llmClientFactory.getDefaultClient();
            LlmParam param = LlmParam.builder()
                    .systemPrompt("你是一个专业的对话摘要助手。")
                    .messages(List.of(Map.of("role", "user", "content", prompt)))
                    .temperature(0.3)
                    .maxTokens(500)
                    .build();

            LlmResponse response = client.chatSync(param);
            if (response.isSuccess()) {
                log.info("Context compressed: {} messages -> {} chars summary",
                        messages.size(), response.getContent().length());
                return response.getContent();
            }
        } catch (Exception e) {
            log.warn("Context compression failed, using simple truncation: {}", e.getMessage());
        }

        // Fallback: 简单截取最后几轮对话
        return "[压缩失败] " + messages.stream()
                .skip(Math.max(0, messages.size() - 3))
                .map(m -> m.getRole() + ": " + (m.getContent().length() > 100
                        ? m.getContent().substring(0, 100) + "..." : m.getContent()))
                .collect(Collectors.joining("; "));
    }

    /**
     * 提取关键信息 (关键词提取)
     */
    public String extractKeywords(List<ContextManager.ContextMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            return "";
        }

        // 简单实现：提取最近几条用户消息的关键词
        return messages.stream()
                .filter(m -> "user".equals(m.getRole()))
                .map(ContextManager.ContextMessage::getContent)
                .limit(5)
                .collect(Collectors.joining(" | "));
    }
}
