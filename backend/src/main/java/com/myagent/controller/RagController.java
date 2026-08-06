package com.myagent.controller;

import com.myagent.dao.dto.ApiResponse;
import com.myagent.plugin.rag.RagService;
import com.myagent.plugin.rag.TextChunker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * RAG 检索增强控制器
 *
 * 提供语义检索和文档索引的 REST API。
 * 知识库管理相关 API 请参见 KnowledgeBaseController。
 */
@Slf4j
@RestController
@RequestMapping("/api/rag")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
public class RagController {

    private final RagService ragService;
    private final TextChunker textChunker;

    /**
     * 语义检索 (支持 kbId 过滤)
     */
    @PostMapping("/search")
    public ApiResponse<Map<String, Object>> search(@RequestBody Map<String, Object> body) {
        String query = (String) body.get("query");
        int topK = body.containsKey("topK") ? ((Number) body.get("topK")).intValue() : 5;
        Long kbId = body.containsKey("kbId") ? ((Number) body.get("kbId")).longValue() : null;
        String keyword = (String) body.get("keyword");
        Double requestedThreshold = readSimilarityThreshold(body);
        double appliedThreshold = ragService.resolveSimilarityThreshold(requestedThreshold);

        List<?> results;
        if (keyword != null && !keyword.isBlank()) {
            // 混合检索
            results = ragService.hybridSearch(kbId, query, keyword, topK, requestedThreshold);
        } else if (kbId != null) {
            // 知识库范围检索
            results = ragService.searchByKb(kbId, query, topK, requestedThreshold);
        } else {
            // 全局检索
            results = ragService.search(query, topK, requestedThreshold);
        }

        String formattedContext = ragService.formatResults(
                results.stream()
                        .map(r -> (com.myagent.plugin.rag.VectorStore.SearchResult) r)
                        .collect(Collectors.toList()));

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("query", query);
        response.put("topK", topK);
        response.put("kbId", kbId != null ? kbId : "");
        response.put("keyword", keyword != null ? keyword : "");
        response.put("appliedSimilarityThreshold", appliedThreshold);
        response.put("thresholdSource", requestedThreshold == null ? "default" : "custom");
        response.put("results", results);
        response.put("resultCount", results.size());
        response.put("formattedContext", formattedContext);
        return ApiResponse.success(response);
    }

    /**
     * 索引文档 (不关联知识库，直接传入内容)
     */
    @PostMapping("/index")
    public ApiResponse<Map<String, Object>> indexDocument(@RequestBody Map<String, Object> body) {
        String content = (String) body.get("content");
        @SuppressWarnings("unchecked")
        Map<String, String> metadata = (Map<String, String>) body.getOrDefault("metadata", Map.of());
        int chunkSize = body.containsKey("chunkSize") ? ((Number) body.get("chunkSize")).intValue() : 500;
        int overlap = body.containsKey("overlap") ? ((Number) body.get("overlap")).intValue() : 50;

        int chunks = ragService.indexDocument(content, metadata, chunkSize, overlap);

        return ApiResponse.success(Map.of(
                "indexed", true,
                "chunks", chunks,
                "chunkSize", chunkSize,
                "overlap", overlap
        ));
    }

    /**
     * 预览分块效果
     */
    @PostMapping("/preview-chunks")
    public ApiResponse<Map<String, Object>> previewChunks(@RequestBody Map<String, Object> body) {
        String content = (String) body.get("content");
        int chunkSize = body.containsKey("chunkSize") ? ((Number) body.get("chunkSize")).intValue() : 500;
        int overlap = body.containsKey("overlap") ? ((Number) body.get("overlap")).intValue() : 50;

        List<TextChunker.TextChunk> chunks = ragService.previewChunks(content, chunkSize, overlap);

        return ApiResponse.success(Map.of(
                "totalChunks", chunks.size(),
                "chunks", chunks.stream().map(c -> Map.of(
                        "id", c.id(),
                        "content", c.content(),
                        "index", c.index(),
                        "offset", Map.of("start", c.startOffset(), "end", c.endOffset()),
                        "estimatedTokens", c.estimatedTokens()
                )).collect(Collectors.toList())
        ));
    }

    /**
     * 获取RAG状态
     */
    @GetMapping("/status")
    public ApiResponse<Map<String, Object>> getStatus() {
        return ApiResponse.success(ragService.getRagStatus());
    }

    private Double readSimilarityThreshold(Map<String, Object> body) {
        Object rawThreshold = body.get("similarityThreshold");
        if (rawThreshold == null) {
            return null;
        }
        if (rawThreshold instanceof Number number) {
            return number.doubleValue();
        }
        throw new IllegalArgumentException("similarityThreshold 必须是数字");
    }
}
