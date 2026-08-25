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
 * 查询侧前置优化 — 查询改写 + 问题拆解。
 *
 * - rewrite：LLM 把口语化、带指代的问题改写成适合知识库检索的独立查询；
 * - decompose：复杂问题拆成多个子查询分别检索，再由 RRF 融合结果。
 *
 * 两个能力都默认关闭（配置开关），失败时静默回退原始查询，不阻断检索。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class QueryPreprocessor {

    private static final String REWRITE_PROMPT = """
            你是企业知识库检索查询改写助手。请把用户提问改写成适合检索的独立查询：
            1. 保留核心信息、专业术语、编号、法条、型号；
            2. 补全指代（它、这个、上文提到的）为具体对象；
            3. 合并对话口语为书面检索式表达。
            只输出改写后的查询文本本身，不要任何解释、引号或前缀。""";

    private static final String DECOMPOSE_PROMPT = """
            判断用户问题是否需要拆分为多个独立子查询以便检索企业知识库。
            对比、多条件、跨主题等复杂问题需要拆分；简单问题无需拆分。
            只输出 JSON 数组，例如 ["子查询1","子查询2"]；无需拆分时输出 ["原问题"]。
            不要输出任何其他内容。""";

    private final LlmClientFactory llmClientFactory;
    private final ObjectMapper objectMapper;
    private final RagConfig ragConfig;

    public boolean rewriteEnabled() {
        return ragConfig.getQuery().isRewriteEnabled();
    }

    public boolean decomposeEnabled() {
        return ragConfig.getQuery().isDecomposeEnabled();
    }

    /** 改写查询；失败或未启用时返回原查询。 */
    public String rewrite(String query) {
        if (query == null || query.isBlank() || !rewriteEnabled()) {
            return query;
        }
        try {
            LlmResponse response = callLlm(REWRITE_PROMPT, query);
            if (response.isSuccess() && response.getContent() != null
                    && !response.getContent().isBlank()) {
                String rewritten = response.getContent().trim();
                log.info("QueryPreprocessor: rewrote '{}' -> '{}'", query, rewritten);
                return rewritten;
            }
            log.warn("QueryPreprocessor: rewrite failed ({}), using original query",
                    response.getErrorMessage());
        } catch (Exception e) {
            log.warn("QueryPreprocessor: rewrite error, using original query: {}", e.getMessage());
        }
        return query;
    }

    /** 拆解问题为多个子查询；未启用或解析失败时返回单元素列表。 */
    public List<String> decompose(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        if (!decomposeEnabled()) {
            return List.of(query);
        }
        try {
            LlmResponse response = callLlm(DECOMPOSE_PROMPT, query);
            if (!response.isSuccess() || response.getContent() == null
                    || response.getContent().isBlank()) {
                log.warn("QueryPreprocessor: decompose failed ({}), using original query",
                        response.getErrorMessage());
                return List.of(query);
            }
            JsonNode node = objectMapper.readTree(extractJsonArray(response.getContent()));
            if (node.isArray()) {
                List<String> subQueries = new ArrayList<>();
                for (JsonNode item : node) {
                    if (item.isTextual() && !item.asText().isBlank()) {
                        subQueries.add(item.asText().trim());
                    }
                }
                if (!subQueries.isEmpty()) {
                    log.info("QueryPreprocessor: decomposed '{}' -> {}", query, subQueries);
                    return subQueries;
                }
            }
        } catch (Exception e) {
            log.warn("QueryPreprocessor: decompose parse error, using original query: {}",
                    e.getMessage());
        }
        return List.of(query);
    }

    private LlmResponse callLlm(String systemPrompt, String userMessage) {
        BaseLlmClient client = llmClientFactory.getDefaultClient();
        String model = ragConfig.getQuery().getModel();
        if (model == null || model.isBlank()) {
            model = client.getModelName();
        }
        LlmParam param = LlmParam.builder()
                .model(model)
                .systemPrompt(systemPrompt)
                .messages(List.of(Map.of("role", "user", "content", userMessage)))
                .temperature(0.0)
                .maxTokens(512)
                .timeout((long) Math.max(1000, ragConfig.getQuery().getTimeoutMs()))
                .build();
        return client.chatSync(param);
    }

    /** LLM 偶尔会输出代码块包裹的 JSON，去掉围栏再解析。 */
    private String extractJsonArray(String content) {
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
