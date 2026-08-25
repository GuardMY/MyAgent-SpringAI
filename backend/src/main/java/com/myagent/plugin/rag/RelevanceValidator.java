package com.myagent.plugin.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.config.RagConfig;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * CRAG 自我校验 — 生成前用 LLM 校验检索片段与问题的相关性。
 *
 * 一次调用批量判断候选片段，只保留 LLM 判定相关的片段；
 * 全部不相关时返回空列表（触发“知识库未查询到相关信息”路径）。
 * 默认关闭；调用或解析失败时 fail-open 保留全部候选，不阻断检索。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RelevanceValidator {

    private static final String VALIDATION_PROMPT = """
            你是知识库检索结果相关性校验器。判断每个片段是否与用户问题相关：
            片段能直接回答、部分回答或提供关键证据即为相关；仅主题相近但内容无关的判为不相关。
            只输出 JSON 对象，键为 "relevant"，值为布尔数组，顺序与片段一致，例如 {"relevant":[true,false,true]}。
            不要输出任何其他内容。""";

    private static final int MAX_DOCUMENT_CHARS = 300;

    private final LlmClientFactory llmClientFactory;
    private final ObjectMapper objectMapper;
    private final RagConfig ragConfig;

    public boolean enabled() {
        return ragConfig.getGeneration().getRelevanceCheck().isEnabled();
    }

    /** 过滤伪相关片段；未启用/失败时原样返回。 */
    public List<VectorStore.SearchResult> filter(String query,
                                                 List<VectorStore.SearchResult> candidates) {
        if (!enabled() || candidates == null || candidates.isEmpty()) {
            return candidates;
        }
        int maxCandidates = Math.max(1, ragConfig.getGeneration().getRelevanceCheck().getMaxCandidates());
        List<VectorStore.SearchResult> toCheck = candidates.stream().limit(maxCandidates).toList();

        try {
            StringBuilder documents = new StringBuilder();
            for (int i = 0; i < toCheck.size(); i++) {
                documents.append("[").append(i).append("] ")
                        .append(truncate(contentOf(toCheck.get(i)), MAX_DOCUMENT_CHARS))
                        .append("\n");
            }
            LlmResponse response = callLlm(VALIDATION_PROMPT,
                    "问题：" + query + "\n片段：\n" + documents);
            if (!response.isSuccess() || response.getContent() == null
                    || response.getContent().isBlank()) {
                log.warn("RelevanceValidator: validation failed ({}), keeping all candidates",
                        response.getErrorMessage());
                return candidates;
            }

            JsonNode node = objectMapper.readTree(extractJsonObject(response.getContent()));
            JsonNode relevant = node.path("relevant");
            if (!relevant.isArray() || relevant.size() != toCheck.size()) {
                log.warn("RelevanceValidator: unexpected response ({}), keeping all candidates",
                        response.getContent());
                return candidates;
            }

            List<VectorStore.SearchResult> kept = new ArrayList<>();
            for (int i = 0; i < relevant.size(); i++) {
                if (relevant.get(i).asBoolean(false)) {
                    kept.add(toCheck.get(i));
                }
            }
            log.info("RelevanceValidator: kept {}/{} candidates for query '{}'",
                    kept.size(), toCheck.size(), query);
            return kept;
        } catch (Exception e) {
            log.warn("RelevanceValidator: error, keeping all candidates: {}", e.getMessage());
            return candidates;
        }
    }

    private LlmResponse callLlm(String systemPrompt, String userMessage) {
        BaseLlmClient client = llmClientFactory.getDefaultClient();
        String model = ragConfig.getGeneration().getRelevanceCheck().getModel();
        if (model == null || model.isBlank()) {
            model = client.getModelName();
        }
        LlmParam param = LlmParam.builder()
                .model(model)
                .systemPrompt(systemPrompt)
                .messages(List.of(Map.of("role", "user", "content", userMessage)))
                .temperature(0.0)
                .maxTokens(512)
                .timeout(30000L)
                .build();
        return client.chatSync(param);
    }

    private String contentOf(VectorStore.SearchResult result) {
        if (result.metadata() == null) {
            return "";
        }
        return result.metadata().getOrDefault("content", "");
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
}
