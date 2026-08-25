package com.myagent.plugin.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * RAG 答案质量评估（LLM-as-judge）。
 *
 * 对一次问答输出两个 0~1 分数：
 * - faithfulness 忠实度：答案是否完全基于给定资料、无编造、无与资料冲突；
 * - answer_relevance 答案相关性：答案是否直接回应问题。
 *
 * 自动化指标仅作参考，仍须配合人工评审（badcase 飞轮）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RagAnswerEvaluator {

    private static final String EVALUATION_PROMPT = """
            你是 RAG 回答质量评估员。根据“问题”和“参考资料”评估给出的“回答”：
            1. faithfulness（忠实度）：回答是否完全基于参考资料，没有编造、没有与资料矛盾；
            2. answer_relevance（答案相关性）：回答是否直接回应了问题。
            只输出 JSON 对象，例如 {"faithfulness":0.9,"answer_relevance":0.8,"reason":"简短理由"}，
            分数为 0 到 1 之间的数字。不要输出其他内容。""";

    private static final int MAX_CHUNK_CHARS = 500;

    private final LlmClientFactory llmClientFactory;
    private final ObjectMapper objectMapper;

    public AnswerScore evaluate(String query, String answer, List<String> chunks) {
        if (query == null || query.isBlank() || answer == null || answer.isBlank()) {
            return new AnswerScore(-1.0, -1.0, "问题或回答为空，无法评估");
        }
        try {
            StringBuilder documents = new StringBuilder();
            if (chunks != null) {
                for (int i = 0; i < chunks.size(); i++) {
                    documents.append("[").append(i + 1).append("] ")
                            .append(truncate(chunks.get(i), MAX_CHUNK_CHARS))
                            .append("\n");
                }
            }
            String userMessage = "问题：" + query + "\n参考资料：\n"
                    + (documents.isEmpty() ? "（无）" : documents)
                    + "\n回答：" + answer;

            BaseLlmClient client = llmClientFactory.getDefaultClient();
            LlmParam param = LlmParam.builder()
                    .model(client.getModelName())
                    .systemPrompt(EVALUATION_PROMPT)
                    .messages(List.of(Map.of("role", "user", "content", userMessage)))
                    .temperature(0.0)
                    .maxTokens(512)
                    .timeout(30000L)
                    .build();
            LlmResponse response = client.chatSync(param);
            if (!response.isSuccess() || response.getContent() == null
                    || response.getContent().isBlank()) {
                log.warn("RagAnswerEvaluator: evaluation failed ({}), returning -1",
                        response.getErrorMessage());
                return new AnswerScore(-1.0, -1.0, "评估调用失败: " + response.getErrorMessage());
            }

            JsonNode node = objectMapper.readTree(extractJsonObject(response.getContent()));
            double faithfulness = node.path("faithfulness").asDouble(-1.0);
            double relevance = node.path("answer_relevance").asDouble(-1.0);
            String reason = node.path("reason").asText("");
            log.info("RagAnswerEvaluator: faithfulness={}, answer_relevance={}, reason={}",
                    faithfulness, relevance, reason);
            return new AnswerScore(faithfulness, relevance, reason);
        } catch (Exception e) {
            log.warn("RagAnswerEvaluator: evaluation error, returning -1: {}", e.getMessage());
            return new AnswerScore(-1.0, -1.0, "评估异常: " + e.getMessage());
        }
    }

    private String truncate(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        return text.length() <= maxChars ? text : text.substring(0, maxChars) + "...";
    }

    private String extractJsonObject(String content) {
        String trimmed = content.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            int lastFence = trimmed.lastIndexOf("```");
            if (firstNewline >= 0 && lastFence > firstNewline) {
                return trimmed.substring(firstNewline + 1, lastFence).trim();
            }
        }
        return trimmed;
    }

    public record AnswerScore(double faithfulness, double answerRelevance, String reason) {
    }
}
