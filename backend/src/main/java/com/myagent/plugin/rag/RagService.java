package com.myagent.plugin.rag;

import com.myagent.dao.entity.KnowledgeChunk;
import com.myagent.dao.entity.KnowledgeDocument;
import com.myagent.dao.mapper.KnowledgeChunkMapper;
import com.myagent.dao.mapper.KnowledgeDocumentMapper;
import com.myagent.config.RagConfig;
import com.myagent.config.CacheConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * RAG 检索增强服务
 *
 * 完整 RAG 流程：
 * 1. 文档摄入: Parse → Chunk → Embed → VectorStore (+ MySQL metadata)
 * 2. 语义检索: Query → Embed → VectorSearch → Rerank → Format
 * 3. 混合检索: 向量相似度 + 关键词匹配 → 融合排序
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RagService {

    private final TextChunker textChunker;
    private final RagConfig ragConfig;
    private final KnowledgeDocumentMapper docMapper;
    private final KnowledgeChunkMapper chunkMapper;

    // 可选的 VectorStore 和 EmbeddingService Bean
    // （当向量数据库或 Embedding 未配置时，这些字段为 null）
    private final List<VectorStore> vectorStores;
    private final List<EmbeddingService> embeddingServices;

    // Optional fields preserve the lightweight constructor used by unit tests
    // and keep RAG usable when Redis is temporarily unavailable.
    private volatile CacheManager cacheManager;
    private volatile RagCacheVersionService cacheVersionService;

    @Autowired(required = false)
    public void setCacheManager(CacheManager cacheManager) {
        this.cacheManager = cacheManager;
    }

    @Autowired(required = false)
    public void setCacheVersionService(RagCacheVersionService cacheVersionService) {
        this.cacheVersionService = cacheVersionService;
    }

    /**
     * 获取默认的 VectorStore
     */
    private VectorStore getVectorStore() {
        if (vectorStores != null && !vectorStores.isEmpty()) {
            return vectorStores.get(0);
        }
        return null;
    }

    /**
     * 获取默认的 EmbeddingService
     */
    private EmbeddingService getEmbeddingService() {
        if (embeddingServices != null && !embeddingServices.isEmpty()) {
            return embeddingServices.get(0);
        }
        return null;
    }

    /**
     * 检查 RAG 是否就绪
     */
    public boolean isReady() {
        return getVectorStore() != null && getEmbeddingService() != null;
    }

    /**
     * 索引文档 (完整管线: 分块 → 向量化 → 入库)
     *
     * @param content  文档内容
     * @param metadata 文档元数据
     * @param chunkSize 分块大小
     * @param overlap   分块重叠
     * @return 索引的分块数量
     */
    public int indexDocument(String content, Map<String, String> metadata,
                              int chunkSize, int overlap) {
        if (content == null || content.isBlank()) {
            return 0;
        }

        EmbeddingService embedder = getEmbeddingService();
        VectorStore store = getVectorStore();

        if (embedder == null || store == null) {
            log.warn("RAG: EmbeddingService/VectorStore not available, skipping ingestion");
            return 0;
        }

        // 1. 文本分块
        List<TextChunker.TextChunk> chunks = textChunker.fixedSizeChunk(content, chunkSize, overlap);
        log.info("RAG: Document chunked into {} pieces (chunkSize={}, overlap={})",
                chunks.size(), chunkSize, overlap);

        // 2. 批量向量化 + 入库.  Batch embedding allows immutable document
        // chunk vectors to be reused across reprocessing and duplicate files.
        List<String> texts = chunks.stream().map(TextChunker.TextChunk::content).toList();
        List<float[]> vectors = embedder.embedBatch(texts);
        if (vectors == null || vectors.size() != chunks.size()) {
            throw new IllegalStateException("Embedding result count mismatch");
        }
        for (int i = 0; i < chunks.size(); i++) {
            TextChunker.TextChunk chunk = chunks.get(i);
            float[] vector = vectors.get(i);
            if (vector == null) {
                throw new IllegalStateException("Embedding result contains an empty vector");
            }
            Map<String, String> chunkMetadata = metadata == null
                    ? new HashMap<>() : new HashMap<>(metadata);
            chunkMetadata.put("content", chunk.content());
            chunkMetadata.put("chunk_id", chunk.id());
            chunkMetadata.put("chunk_index", String.valueOf(chunk.index()));
            store.insert(chunk.id(), vector, chunkMetadata);
        }

        bumpCorpusVersion();

        return chunks.size();
    }

    /**
     * 全局语义检索
     */
    public List<VectorStore.SearchResult> search(String query, int topK) {
        return search(query, topK, null);
    }

    /**
     * 全局语义检索，可针对单次请求覆盖默认相似度阈值。
     */
    public List<VectorStore.SearchResult> search(String query, int topK,
                                                  Double similarityThreshold) {
        EmbeddingService embedder = getEmbeddingService();
        VectorStore store = getVectorStore();

        if (embedder == null || store == null) {
            log.debug("RAG: Not ready for search");
            return List.of();
        }

        double threshold = resolveSimilarityThreshold(similarityThreshold);
        return cachedSearch("semantic", null, query, null, topK, threshold,
                () -> {
                    float[] queryVector = embedder.embed(query);
                    return store.search(queryVector, topK, null, threshold);
                });
    }

    /**
     * 按知识库进行语义检索
     *
     * @param kbId  知识库ID (用于过滤)
     * @param query 查询文本
     * @param topK  返回Top-K结果
     */
    public List<VectorStore.SearchResult> searchByKb(Long kbId, String query, int topK) {
        return searchByKb(kbId, query, topK, null);
    }

    /**
     * 在指定知识库中检索，可针对单次请求覆盖默认相似度阈值。
     */
    public List<VectorStore.SearchResult> searchByKb(Long kbId, String query, int topK,
                                                      Double similarityThreshold) {
        EmbeddingService embedder = getEmbeddingService();
        VectorStore store = getVectorStore();

        if (embedder == null || store == null) {
            log.debug("RAG: Not ready for search");
            return List.of();
        }

        Map<String, String> filter = Map.of("kb_id", String.valueOf(kbId));
        double threshold = resolveSimilarityThreshold(similarityThreshold);
        return cachedSearch("semantic", kbId, query, null, topK, threshold,
                () -> {
                    float[] queryVector = embedder.embed(query);
                    return store.search(queryVector, topK, filter, threshold);
                });
    }

    /**
     * 混合检索 (向量 + 关键词)
     */
    public List<VectorStore.SearchResult> hybridSearch(Long kbId, String query, String keyword, int topK) {
        return hybridSearch(kbId, query, keyword, topK, null);
    }

    /**
     * 混合检索，可针对单次请求覆盖默认相似度阈值。
     */
    public List<VectorStore.SearchResult> hybridSearch(Long kbId, String query, String keyword, int topK,
                                                        Double similarityThreshold) {
        EmbeddingService embedder = getEmbeddingService();
        VectorStore store = getVectorStore();

        if (embedder == null || store == null) {
            return List.of();
        }

        Map<String, String> filter = kbId != null
                ? Map.of("kb_id", String.valueOf(kbId))
                : null;
        double threshold = resolveSimilarityThreshold(similarityThreshold);
        String mode = keyword != null && !keyword.isBlank() ? "hybrid" : "semantic";
        return cachedSearch(mode, kbId, query, keyword, topK, threshold,
                () -> {
                    float[] queryVector = embedder.embed(query);
                    if (keyword != null && !keyword.isBlank()) {
                        return store.hybridSearch(queryVector, keyword, topK, filter, threshold);
                    }
                    return store.search(queryVector, topK, filter, threshold);
                });
    }

    /**
     * Resolves the default threshold without mutating global configuration so
     * simultaneous search requests cannot affect one another.
     */
    public double resolveSimilarityThreshold(Double similarityThreshold) {
        double threshold = similarityThreshold != null
                ? similarityThreshold
                : ragConfig.getRetrieval().getSimilarityThreshold();
        if (!Double.isFinite(threshold) || threshold < 0.0 || threshold > 1.0) {
            throw new IllegalArgumentException("similarityThreshold 必须是 0 到 1 之间的数字");
        }
        return threshold;
    }

    /**
     * 删除文档的所有向量
     */
    public void deleteByDocument(Long docId) {
        VectorStore store = getVectorStore();
        if (store == null) return;

        List<KnowledgeChunk> chunks = chunkMapper.findByDocId(docId);
        for (KnowledgeChunk chunk : chunks) {
            try {
                store.delete(chunk.getVectorId());
            } catch (Exception e) {
                log.warn("RAG: failed to delete vector {}: {}", chunk.getVectorId(), e.getMessage());
            }
        }
        log.info("RAG: deleted {} vectors for doc {}", chunks.size(), docId);
        if (!chunks.isEmpty()) {
            bumpCorpusVersion();
        }
    }

    private List<VectorStore.SearchResult> cachedSearch(String mode, Long kbId, String query,
                                                         String keyword, int topK, double threshold,
                                                         Supplier<List<VectorStore.SearchResult>> loader) {
        String key = ragSearchKey(mode, kbId, query, keyword, topK, threshold);
        Cache cache = cache(CacheConfig.RAG_SEARCH);
        if (cache != null) {
            try {
                List<VectorStore.SearchResult> cached = toSearchResults(cache.get(key));
                if (cached != null) {
                    return cached;
                }
            } catch (RuntimeException e) {
                log.trace("RAG result cache read failed: {}", e.getMessage());
            }
        }

        List<VectorStore.SearchResult> loaded = loader.get();
        List<VectorStore.SearchResult> result = loaded == null ? List.of() : List.copyOf(loaded);
        if (cache != null) {
            try {
                cache.put(key, result);
            } catch (RuntimeException e) {
                log.trace("RAG result cache write failed: {}", e.getMessage());
            }
        }
        return result;
    }

    private String ragSearchKey(String mode, Long kbId, String query, String keyword,
                                int topK, double threshold) {
        long version = cacheVersionService == null ? 0L : cacheVersionService.currentVersion();
        EmbeddingService embedder = getEmbeddingService();
        VectorStore store = getVectorStore();
        String model = embedder == null ? "unknown" : safe(embedder.getModelName());
        String storeName = store == null ? "unknown" : safe(store.getStoreName());
        String corpusIdentity = vectorCorpusIdentity();
        String scope = cacheScope();
        return "rag-search:v1:" + scope
                + ":g" + version
                + ":" + storeName
                + ":store" + corpusIdentity
                + ":" + model
                + ":" + (kbId == null ? "global" : kbId)
                + ":" + safe(mode)
                + ":q" + sha256(normalize(query))
                + ":k" + (keyword == null || keyword.isBlank() ? "none" : sha256(normalize(keyword)))
                + ":top" + topK
                + ":threshold" + Double.toString(threshold);
    }

    /** Hash endpoint + collection, but never include a vector-store credential in a cache key. */
    private String vectorCorpusIdentity() {
        String store = normalize(ragConfig.getVectorStore()).toLowerCase(Locale.ROOT);
        String endpoint;
        String collection;
        switch (store) {
            case "milvus" -> {
                endpoint = ragConfig.getMilvus().getUrl();
                collection = ragConfig.getMilvus().getCollectionName();
            }
            case "weaviate" -> {
                endpoint = ragConfig.getWeaviate().getUrl();
                collection = ragConfig.getWeaviate().getCollectionName();
            }
            default -> {
                endpoint = ragConfig.getQdrant().getUrl();
                collection = ragConfig.getQdrant().getCollectionName();
            }
        }
        return sha256(store + "|" + normalize(endpoint) + "|" + normalize(collection));
    }

    private Cache cache(String name) {
        if (cacheManager == null) return null;
        try {
            return cacheManager.getCache(name);
        } catch (RuntimeException e) {
            log.trace("RAG cache unavailable: {}", e.getMessage());
            return null;
        }
    }

    private List<VectorStore.SearchResult> toSearchResults(Cache.ValueWrapper wrapper) {
        if (wrapper == null || wrapper.get() == null) return null;
        Object value = wrapper.get();
        if (!(value instanceof List<?> values)) return null;
        List<VectorStore.SearchResult> results = new ArrayList<>(values.size());
        for (Object item : values) {
            if (item instanceof VectorStore.SearchResult result) {
                results.add(result);
                continue;
            }
            if (!(item instanceof Map<?, ?> map)) return null;
            Object id = map.get("id");
            Object score = map.get("score");
            Object metadata = map.get("metadata");
            if (id == null || !(score instanceof Number number)) return null;
            Map<String, String> convertedMetadata = new LinkedHashMap<>();
            if (metadata instanceof Map<?, ?> metadataMap) {
                metadataMap.forEach((key, val) -> {
                    if (key != null && val != null) convertedMetadata.put(String.valueOf(key), String.valueOf(val));
                });
            }
            results.add(new VectorStore.SearchResult(String.valueOf(id), number.doubleValue(),
                    convertedMetadata));
        }
        return List.copyOf(results);
    }

    private void bumpCorpusVersion() {
        if (cacheVersionService != null) {
            cacheVersionService.bump();
        }
    }

    private String cacheScope() {
        try {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication != null && authentication.isAuthenticated()
                    && authentication.getPrincipal() instanceof com.myagent.plugin.auth.UserService.UserPrincipal principal) {
                return safe(principal.userId());
            }
        } catch (RuntimeException ignored) {
            // Security context is absent in scheduled jobs and unit tests.
        }
        return "public";
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    private static String safe(String value) {
        if (value == null || value.isBlank()) return "unknown";
        return value.trim().replaceAll("[^A-Za-z0-9._~-]", "_");
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte b : digest) result.append(String.format(Locale.ROOT, "%02x", b));
            return result.toString();
        } catch (Exception e) {
            return Integer.toHexString(value.hashCode());
        }
    }

    /**
     * 将检索结果格式化为 RAG 上下文文本
     */
    public String formatResults(List<VectorStore.SearchResult> results) {
        if (results == null || results.isEmpty()) {
            return "";
        }

        StringBuilder sb = new StringBuilder("## 相关文档片段\n\n");
        for (int i = 0; i < results.size(); i++) {
            VectorStore.SearchResult result = results.get(i);
            sb.append("**片段").append(i + 1).append("**")
                    .append(" (相关度: ").append(String.format("%.2f", result.score())).append(")");

            // 尝试显示来源信息
            String kbId = result.metadata() != null ? result.metadata().get("kb_id") : null;
            String docId = result.metadata() != null ? result.metadata().get("doc_id") : null;
            if (kbId != null && docId != null) {
                sb.append(" [KB:").append(kbId).append(" Doc:").append(docId).append("]");
            }
            sb.append("\n> ");

            String content = result.metadata() != null
                    ? result.metadata().getOrDefault("content", "")
                    : "";
            if (content.length() > 500) {
                content = content.substring(0, 500) + "...";
            }
            sb.append(content).append("\n\n");
        }
        return sb.toString();
    }

    /**
     * 预览分块效果
     */
    public List<TextChunker.TextChunk> previewChunks(String content, int chunkSize, int overlap) {
        return textChunker.fixedSizeChunk(content, chunkSize, overlap);
    }

    /**
     * 获取RAG状态信息
     */
    public Map<String, Object> getRagStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("embedding_services", embeddingServices != null ? embeddingServices.size() : 0);
        status.put("vector_stores", vectorStores != null ? vectorStores.size() : 0);
        status.put("ready", isReady());

        EmbeddingService embedder = getEmbeddingService();
        if (embedder != null) {
            status.put("embedding_model", embedder.getModelName());
            status.put("embedding_dimension", embedder.getDimension());
        }

        VectorStore store = getVectorStore();
        if (store != null) {
            status.put("vector_store", store.getStoreName());
            try {
                status.put("vector_count", store.count());
            } catch (Exception e) {
                status.put("vector_count", "N/A");
            }
        }

        status.put("config", Map.of(
                "chunk_default_size", ragConfig.getChunk().getDefaultSize(),
                "chunk_default_overlap", ragConfig.getChunk().getDefaultOverlap(),
                "retrieval_default_top_k", ragConfig.getRetrieval().getDefaultTopK(),
                "similarity_threshold", ragConfig.getRetrieval().getSimilarityThreshold(),
                "vector_store", ragConfig.getVectorStore()
        ));

        return status;
    }
}
