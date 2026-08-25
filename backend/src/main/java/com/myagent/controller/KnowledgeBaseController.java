package com.myagent.controller;

import com.myagent.dao.dto.ApiResponse;
import com.myagent.dao.dto.KnowledgeBaseDTO;
import com.myagent.dao.dto.KnowledgeDocumentDTO;
import com.myagent.dao.entity.KnowledgeBase;
import com.myagent.dao.entity.KnowledgeChunk;
import com.myagent.dao.entity.KnowledgeDocument;
import com.myagent.plugin.rag.RagService;
import com.myagent.plugin.rag.VectorStore;
import com.myagent.service.KnowledgeBaseService;
import com.myagent.service.KnowledgeDocumentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 知识库管理控制器
 *
 * 提供知识库和文档的 CRUD REST API，以及知识库级别的检索功能。
 */
@Slf4j
@RestController
@RequestMapping("/api/knowledge-base")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
public class KnowledgeBaseController {

    private final KnowledgeBaseService kbService;
    private final KnowledgeDocumentService docService;
    private final RagService ragService;

    // ── 知识库 CRUD ─────────────────────────────────────────────────

    /**
     * 创建知识库
     */
    @PostMapping
    public ApiResponse<Map<String, Object>> create(@RequestBody KnowledgeBaseDTO dto) {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setName(dto.getName());
        kb.setDescription(dto.getDescription());
        if (dto.getChunkSize() != null) kb.setChunkSize(dto.getChunkSize());
        if (dto.getChunkOverlap() != null) kb.setChunkOverlap(dto.getChunkOverlap());
        if (dto.getChunkStrategy() != null && !dto.getChunkStrategy().isBlank()) {
            kb.setChunkStrategy(dto.getChunkStrategy());
        }

        kb = kbService.createKnowledgeBase(kb);
        return ApiResponse.success(kbToMap(kb));
    }

    /**
     * 列出所有知识库
     */
    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list() {
        List<KnowledgeBase> kbs = kbService.listKnowledgeBases();
        List<Map<String, Object>> result = kbs.stream()
                .map(KnowledgeBaseController::kbToMap)
                .collect(Collectors.toList());
        return ApiResponse.success(result);
    }

    /**
     * 获取知识库详情
     */
    @GetMapping("/{id}")
    public ApiResponse<Map<String, Object>> getById(@PathVariable Long id) {
        KnowledgeBase kb = kbService.getKnowledgeBase(id);
        return ApiResponse.success(kbToMap(kb));
    }

    /**
     * 更新知识库
     */
    @PutMapping("/{id}")
    public ApiResponse<Map<String, Object>> update(@PathVariable Long id,
                                                    @RequestBody KnowledgeBaseDTO dto) {
        KnowledgeBase update = new KnowledgeBase();
        if (dto.getName() != null) update.setName(dto.getName());
        if (dto.getDescription() != null) update.setDescription(dto.getDescription());
        if (dto.getChunkSize() != null) update.setChunkSize(dto.getChunkSize());
        if (dto.getChunkOverlap() != null) update.setChunkOverlap(dto.getChunkOverlap());
        if (dto.getChunkStrategy() != null && !dto.getChunkStrategy().isBlank()) {
            update.setChunkStrategy(dto.getChunkStrategy());
        }

        KnowledgeBase kb = kbService.updateKnowledgeBase(id, update);
        return ApiResponse.success(kbToMap(kb));
    }

    /**
     * 删除知识库
     */
    @DeleteMapping("/{id}")
    public ApiResponse<Map<String, String>> delete(@PathVariable Long id) {
        // 先删除向量数据
        List<KnowledgeDocument> docs = kbService.getDocuments(id);
        for (KnowledgeDocument doc : docs) {
            ragService.deleteByDocument(doc.getId());
        }
        // 级联删除
        kbService.deleteKnowledgeBase(id);
        return ApiResponse.success(Map.of("deleted", "true", "id", String.valueOf(id)));
    }

    // ── 文档管理 ────────────────────────────────────────────────────

    /**
     * 获取知识库的文档列表
     */
    @GetMapping("/{kbId}/documents")
    public ApiResponse<List<Map<String, Object>>> getDocuments(@PathVariable Long kbId) {
        List<KnowledgeDocument> docs = kbService.getDocuments(kbId);
        List<Map<String, Object>> result = docs.stream()
                .map(KnowledgeBaseController::docToMap)
                .collect(Collectors.toList());
        return ApiResponse.success(result);
    }

    /**
     * 手动录入文档
     */
    @PostMapping("/{kbId}/documents")
    public ApiResponse<Map<String, Object>> addDocument(@PathVariable Long kbId,
                                                         @RequestBody KnowledgeDocumentDTO dto) {
        String fileType = dto.getFileType() != null ? dto.getFileType() : "text/markdown";
        KnowledgeDocument doc = docService.addDocument(kbId, dto.getTitle(), dto.getContent(), fileType);
        return ApiResponse.success(docToMap(doc));
    }

    /**
     * 上传文件录入文档
     */
    @PostMapping("/{kbId}/upload")
    public ApiResponse<Map<String, Object>> uploadDocument(@PathVariable Long kbId,
                                                            @RequestParam("file") MultipartFile file) {
        try {
            KnowledgeDocument doc = docService.uploadDocument(kbId, file);
            return ApiResponse.success(docToMap(doc));
        } catch (Exception e) {
            log.error("Upload failed: {}", e.getMessage(), e);
            return ApiResponse.error("文件上传失败: " + e.getMessage());
        }
    }

    /**
     * 删除文档
     */
    @DeleteMapping("/{kbId}/documents/{docId}")
    public ApiResponse<Map<String, String>> deleteDocument(@PathVariable Long kbId,
                                                            @PathVariable Long docId) {
        ragService.deleteByDocument(docId);
        docService.deleteDocument(docId);
        return ApiResponse.success(Map.of("deleted", "true", "id", String.valueOf(docId)));
    }

    /**
     * 获取文档分块
     */
    @GetMapping("/{kbId}/documents/{docId}/chunks")
    public ApiResponse<List<Map<String, Object>>> getChunks(@PathVariable Long kbId,
                                                             @PathVariable Long docId) {
        List<KnowledgeChunk> chunks = docService.getDocumentChunks(docId);
        List<Map<String, Object>> result = chunks.stream()
                .map(c -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", c.getId());
                    m.put("chunkIndex", c.getChunkIndex());
                    m.put("content", c.getContent());
                    m.put("vectorId", c.getVectorId());
                    m.put("tokenCount", c.getTokenCount());
                    m.put("createTime", c.getCreateTime() != null ? c.getCreateTime().toString() : null);
                    return m;
                })
                .collect(Collectors.toList());
        return ApiResponse.success(result);
    }

    /**
     * 重新处理文档
     */
    @PostMapping("/{kbId}/documents/{docId}/reprocess")
    public ApiResponse<Map<String, String>> reprocessDocument(@PathVariable Long kbId,
                                                               @PathVariable Long docId) {
        docService.reprocessDocument(docId);
        return ApiResponse.success(Map.of(
                "status", "processing",
                "id", String.valueOf(docId)
        ));
    }

    // ── 知识库检索 ──────────────────────────────────────────────────

    /**
     * 在指定知识库内检索
     */
    @PostMapping("/{kbId}/search")
    public ApiResponse<Map<String, Object>> search(@PathVariable Long kbId,
                                                    @RequestBody Map<String, Object> body) {
        String query = (String) body.get("query");
        int topK = body.containsKey("topK") ? ((Number) body.get("topK")).intValue() : 5;
        String keyword = (String) body.get("keyword");
        Double requestedThreshold = readSimilarityThreshold(body);
        Map<String, String> metadataFilter = readMetadataFilter(body);
        double appliedThreshold = ragService.resolveSimilarityThreshold(requestedThreshold);

        List<VectorStore.SearchResult> results;
        if (keyword != null && !keyword.isBlank()) {
            results = metadataFilter == null
                    ? ragService.hybridSearch(kbId, query, keyword, topK, requestedThreshold)
                    : ragService.hybridSearch(kbId, query, keyword, topK, requestedThreshold,
                            metadataFilter);
        } else {
            results = metadataFilter == null
                    ? ragService.searchByKb(kbId, query, topK, requestedThreshold)
                    : ragService.searchByKb(kbId, query, topK, requestedThreshold, metadataFilter);
        }

        String formattedContext = ragService.formatResults(results);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("query", query);
        response.put("kbId", kbId);
        response.put("topK", topK);
        response.put("appliedSimilarityThreshold", appliedThreshold);
        response.put("thresholdSource", requestedThreshold == null ? "default" : "custom");
        response.put("metadataFilter", metadataFilter != null ? metadataFilter : Map.of());
        response.put("results", results);
        response.put("resultCount", results.size());
        response.put("formattedContext", formattedContext);
        return ApiResponse.success(response);
    }

    // ── Helpers ─────────────────────────────────────────────────────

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

    @SuppressWarnings("unchecked")
    private Map<String, String> readMetadataFilter(Map<String, Object> body) {
        Object raw = body.get("metadataFilter");
        if (!(raw instanceof Map<?, ?> map)) {
            return null;
        }
        Map<String, String> filter = new LinkedHashMap<>();
        map.forEach((key, value) -> {
            if (key != null && value != null) {
                filter.put(String.valueOf(key), String.valueOf(value));
            }
        });
        return filter.isEmpty() ? null : filter;
    }

    static Map<String, Object> kbToMap(KnowledgeBase kb) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", kb.getId());
        m.put("name", kb.getName());
        m.put("description", kb.getDescription());
        m.put("embeddingModel", kb.getEmbeddingModel());
        m.put("chunkSize", kb.getChunkSize());
        m.put("chunkOverlap", kb.getChunkOverlap());
        m.put("chunkStrategy", kb.getChunkStrategy());
        m.put("docCount", kb.getDocCount());
        m.put("chunkCount", kb.getChunkCount());
        m.put("createTime", kb.getCreateTime() != null ? kb.getCreateTime().toString() : null);
        m.put("updateTime", kb.getUpdateTime() != null ? kb.getUpdateTime().toString() : null);
        return m;
    }

    static Map<String, Object> docToMap(KnowledgeDocument doc) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", doc.getId());
        m.put("kbId", doc.getKbId());
        m.put("title", doc.getTitle());
        m.put("fileName", doc.getFileName());
        m.put("fileType", doc.getFileType());
        m.put("sourceType", doc.getSourceType());
        m.put("status", doc.getStatus());
        m.put("chunkCount", doc.getChunkCount());
        m.put("errorMsg", doc.getErrorMsg());
        m.put("createTime", doc.getCreateTime() != null ? doc.getCreateTime().toString() : null);
        m.put("updateTime", doc.getUpdateTime() != null ? doc.getUpdateTime().toString() : null);
        return m;
    }
}
