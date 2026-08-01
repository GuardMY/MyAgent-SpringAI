package com.myagent.controller;

import com.myagent.dao.dto.ApiResponse;
import com.myagent.plugin.rag.RagService;
import com.myagent.plugin.rag.TextChunker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * RAG检索增强控制器 — 预留扩展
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
     * 检索相关文档
     */
    @PostMapping("/search")
    public ApiResponse<Map<String, Object>> search(@RequestBody Map<String, Object> body) {
        String query = (String) body.get("query");
        int topK = body.containsKey("topK") ? ((Number) body.get("topK")).intValue() : 5;

        var results = ragService.search(query, topK);
        String formattedContext = ragService.formatResults(results);

        return ApiResponse.success(Map.of(
                "query", query,
                "topK", topK,
                "results", results,
                "formattedContext", formattedContext
        ));
    }

    /**
     * 索引文档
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
}
