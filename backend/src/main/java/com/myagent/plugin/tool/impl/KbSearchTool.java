package com.myagent.plugin.tool.impl;

import com.myagent.plugin.rag.RagService;
import com.myagent.plugin.rag.VectorStore;
import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 知识库检索工具 — 对标 Dify 知识库 / Coze 知识库 / 钉钉 AI 企业文档检索
 *
 * 封装已有的 RagService，让 Agent 能检索企业私有知识库中的文档。
 * 支持语义检索和混合检索两种模式。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KbSearchTool implements ToolExecutor {

    private final RagService ragService;

    private static final String NAME = "kb_search";

    @Override
    public ToolResult execute(Map<String, Object> parameters) {
        long start = System.currentTimeMillis();
        String query = (String) parameters.getOrDefault("query", "");
        int topK = parameters.containsKey("topK")
                ? ((Number) parameters.get("topK")).intValue()
                : 5;
        String mode = (String) parameters.getOrDefault("mode", "semantic");
        String keyword = (String) parameters.getOrDefault("keyword", query);

        if (query == null || query.isBlank()) {
            return ToolResult.fail("检索查询不能为空", System.currentTimeMillis() - start);
        }

        try {
            List<VectorStore.SearchResult> results;
            if ("hybrid".equals(mode)) {
                results = ragService.hybridSearch(null, query, keyword, topK);
            } else {
                results = ragService.search(query, topK);
            }

            if (results.isEmpty()) {
                return ToolResult.ok("未在知识库中找到与 \"" + query + "\" 相关的文档。",
                        System.currentTimeMillis() - start);
            }

            String formatted = ragService.formatResults(results);
            long duration = System.currentTimeMillis() - start;
            log.info("KbSearch completed: query='{}', topK={}, mode={}, results={}, duration={}ms",
                    query, topK, mode, results.size(), duration);
            return ToolResult.ok(formatted, duration);

        } catch (Exception e) {
            log.error("KbSearch failed: query='{}'", query, e);
            return ToolResult.fail("知识库检索失败: " + e.getMessage(),
                    System.currentTimeMillis() - start);
        }
    }

    @Override
    public ValidationResult validate(Map<String, Object> parameters) {
        String query = (String) parameters.getOrDefault("query", "");
        if (query.isBlank()) {
            return ValidationResult.fail("参数 query (检索查询) 不能为空");
        }
        return ValidationResult.ok();
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description("""
                        知识库检索工具：从企业私有知识库中搜索相关文档。
                        适用于：
                        - 查询公司内部文档、规章制度、技术规范
                        - 检索已索引的产品手册、FAQ
                        - 查找历史项目文档和知识沉淀
                        支持语义检索和混合检索(关键词+语义)两种模式。""")
                .parametersSchema(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "query", Map.of("type", "string", "description", "检索查询文本，用自然语言描述你想查找的内容"),
                                "topK", Map.of("type", "integer", "description", "返回结果数量，默认5"),
                                "mode", Map.of("type", "string", "description", "检索模式：semantic(语义检索) 或 hybrid(混合检索)", "enum", List.of("semantic", "hybrid")),
                                "keyword", Map.of("type", "string", "description", "混合检索时的关键词(仅 mode=hybrid 时有效)")
                        ),
                        "required", List.of("query")
                ))
                .category("function")
                .requireAuth(false)
                .enabled(true)
                .timeout(15000)
                .build();
    }

    @Override
    public String getName() {
        return NAME;
    }
}
