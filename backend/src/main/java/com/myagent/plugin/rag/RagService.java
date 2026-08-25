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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.Comparator;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * RAG 检索增强服务
 *
 * 完整 RAG 流程：
 * 1. 文档摄入: Parse → Clean → Chunk(递归/FAQ/差异化策略) → Embed → VectorStore (+ 元数据)
 * 2. 检索链路: Query → Embed → 向量/混合召回 Top-N → Reranker → 时效加权 → Top-K
 * 3. 生成约束: 去重压缩 + 引用溯源 + 强约束 Prompt
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RagService {

    private final TextChunker textChunker;
    private final RagConfig ragConfig;
    private final KnowledgeDocumentMapper docMapper;
    private final KnowledgeChunkMapper chunkMapper;
    private final DocumentCleaner documentCleaner;

    // 可选的 VectorStore 和 EmbeddingService Bean
    // （当向量数据库或 Embedding 未配置时，这些字段为 null）
    private final List<VectorStore> vectorStores;
    private final List<EmbeddingService> embeddingServices;
    private final List<Reranker> rerankers;

    // Optional fields preserve the lightweight constructor used by unit tests
    // and keep RAG usable when Redis is temporarily unavailable.
    private volatile CacheManager cacheManager;
    private volatile RagCacheVersionService cacheVersionService;
    private volatile RagTraceLogger traceLogger;
    private volatile SemanticChunker semanticChunker;
    private volatile RelevanceValidator relevanceValidator;

    @Autowired(required = false)
    public void setCacheManager(CacheManager cacheManager) {
        this.cacheManager = cacheManager;
    }

    @Autowired(required = false)
    public void setCacheVersionService(RagCacheVersionService cacheVersionService) {
        this.cacheVersionService = cacheVersionService;
    }

    @Autowired(required = false)
    public void setTraceLogger(RagTraceLogger traceLogger) {
        this.traceLogger = traceLogger;
    }

    @Autowired(required = false)
    public void setSemanticChunker(SemanticChunker semanticChunker) {
        this.semanticChunker = semanticChunker;
    }

    @Autowired(required = false)
    public void setRelevanceValidator(RelevanceValidator relevanceValidator) {
        this.relevanceValidator = relevanceValidator;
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

        // 1. 清洗 + 分块（按策略：标题 → 段落 → 句子）
        String cleaned = documentCleaner.clean(content);
        if (cleaned == null || cleaned.isBlank()) {
            log.warn("RAG: document content is blank after cleaning, skipping ingestion");
            return 0;
        }
        String strategy = ragConfig.getChunk().getStrategy();
        if (metadata != null && metadata.containsKey("chunk_strategy")
                && !metadata.get("chunk_strategy").isBlank()) {
            strategy = metadata.get("chunk_strategy");
        }
        List<TextChunker.TextChunk> chunks = "semantic".equals(strategy)
                ? semanticChunker.chunk(cleaned, chunkSize, overlap)
                : textChunker.chunk(cleaned, strategy, chunkSize, overlap);
        log.info("RAG: Document chunked into {} pieces (strategy={}, chunkSize={}, overlap={})",
                chunks.size(), strategy, chunkSize, overlap);

        if (chunks.isEmpty()) {
            return 0;
        }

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
            Map<String, String> chunkMetadata = enrichChunkMetadata(metadata, chunk);
            chunkMetadata.put("content", chunk.content());
            chunkMetadata.put("chunk_id", chunk.id());
            chunkMetadata.put("chunk_index", String.valueOf(chunk.index()));
            store.insert(chunk.id(), vector, chunkMetadata);
        }

        bumpCorpusVersion();

        return chunks.size();
    }

    /**
     * 为 chunk 补齐生产级元数据：文档名、来源、版本、时间、权限标签。
     * 这些字段用于检索过滤、时效加权、溯源与权限隔离。
     */
    private Map<String, String> enrichChunkMetadata(Map<String, String> metadata,
                                                    TextChunker.TextChunk chunk) {
        Map<String, String> enriched = metadata == null
                ? new HashMap<>() : new HashMap<>(metadata);
        enriched.putIfAbsent("doc_title", enriched.getOrDefault("title", "manual"));
        enriched.putIfAbsent("file_name", "");
        enriched.putIfAbsent("source_type", "manual");
        enriched.putIfAbsent("file_type", "text/markdown");
        enriched.putIfAbsent("doc_time", LocalDateTime.now().toString());
        enriched.putIfAbsent("version", "v1");
        enriched.putIfAbsent("permission", "public");
        return enriched;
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
        return search(query, topK, similarityThreshold, null);
    }

    /**
     * 全局语义检索，支持元数据过滤（时间范围、文档类型、版本、权限标签等）。
     */
    public List<VectorStore.SearchResult> search(String query, int topK,
                                                  Double similarityThreshold,
                                                  Map<String, String> metadataFilter) {
        EmbeddingService embedder = getEmbeddingService();
        VectorStore store = getVectorStore();

        if (embedder == null || store == null) {
            log.debug("RAG: Not ready for search");
            return List.of();
        }

        double threshold = resolveSimilarityThreshold(similarityThreshold);
        Map<String, String> filter = mergeFilter(null, metadataFilter);
        long startedAt = System.currentTimeMillis();
        List<VectorStore.SearchResult> results = cachedSearch(
                "semantic", null, query, null, topK, threshold, filter,
                () -> {
                    float[] queryVector = embedder.embed(query);
                    return store.search(queryVector, candidateK(topK),
                            storeFilter(filter), threshold);
                });
        traceSearch("semantic", null, query, filter, topK, results, startedAt);
        return results;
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
        return searchByKb(kbId, query, topK, similarityThreshold, null);
    }

    /**
     * 在指定知识库中检索，可针对单次请求覆盖默认相似度阈值，
     * 并支持元数据过滤（时间范围、文档类型、版本、权限标签等）。
     */
    public List<VectorStore.SearchResult> searchByKb(Long kbId, String query, int topK,
                                                      Double similarityThreshold,
                                                      Map<String, String> metadataFilter) {
        EmbeddingService embedder = getEmbeddingService();
        VectorStore store = getVectorStore();

        if (embedder == null || store == null) {
            log.debug("RAG: Not ready for search");
            return List.of();
        }

        Map<String, String> filter = mergeFilter(kbId, metadataFilter);
        double threshold = resolveSimilarityThreshold(similarityThreshold);
        long startedAt = System.currentTimeMillis();
        List<VectorStore.SearchResult> results = cachedSearch(
                "semantic", kbId, query, null, topK, threshold, filter,
                () -> {
                    float[] queryVector = embedder.embed(query);
                    return store.search(queryVector, candidateK(topK),
                            storeFilter(filter), threshold);
                });
        traceSearch("semantic", kbId, query, filter, topK, results, startedAt);
        return results;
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
        return hybridSearch(kbId, query, keyword, topK, similarityThreshold, null);
    }

    /**
     * 混合检索（向量 + 关键词），支持元数据过滤与时效加权。
     */
    public List<VectorStore.SearchResult> hybridSearch(Long kbId, String query, String keyword, int topK,
                                                        Double similarityThreshold,
                                                        Map<String, String> metadataFilter) {
        EmbeddingService embedder = getEmbeddingService();
        VectorStore store = getVectorStore();

        if (embedder == null || store == null) {
            return List.of();
        }

        Map<String, String> filter = mergeFilter(kbId, metadataFilter);
        double threshold = resolveSimilarityThreshold(similarityThreshold);
        String mode = keyword != null && !keyword.isBlank() ? "hybrid" : "semantic";
        long startedAt = System.currentTimeMillis();
        List<VectorStore.SearchResult> results = cachedSearch(
                mode, kbId, query, keyword, topK, threshold, filter,
                () -> {
                    float[] queryVector = embedder.embed(query);
                    if (keyword != null && !keyword.isBlank()) {
                        return store.hybridSearch(queryVector, keyword, candidateK(topK),
                                storeFilter(filter), threshold);
                    }
                    return store.search(queryVector, candidateK(topK),
                            storeFilter(filter), threshold);
                });
        traceSearch(mode, kbId, query, filter, topK, results, startedAt);
        return results;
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
                                                         Map<String, String> filter,
                                                         Supplier<List<VectorStore.SearchResult>> loader) {
        String key = ragSearchKey(mode, kbId, query, keyword, topK, threshold, filter);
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
        List<VectorStore.SearchResult> result = postProcess(query, loaded, topK, filter);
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
                                int topK, double threshold, Map<String, String> filter) {
        long version = cacheVersionService == null ? 0L : cacheVersionService.currentVersion();
        EmbeddingService embedder = getEmbeddingService();
        VectorStore store = getVectorStore();
        Reranker reranker = primaryReranker();
        String model = embedder == null ? "unknown" : safe(embedder.getModelName());
        String storeName = store == null ? "unknown" : safe(store.getStoreName());
        String rerankIdentity = reranker == null ? "none"
                : safe(reranker.getType()) + ":" + safe(reranker.getModelName());
        String corpusIdentity = vectorCorpusIdentity();
        String scope = cacheScope();
        return "rag-search:v1:" + scope
                + ":g" + version
                + ":" + storeName
                + ":store" + corpusIdentity
                + ":" + model
                + ":rr" + rerankIdentity
                + ":td" + timeDecayIdentity()
                + ":cr" + relevanceCheckIdentity()
                + ":" + (kbId == null ? "global" : kbId)
                + ":" + safe(mode)
                + ":q" + sha256(normalize(query))
                + ":k" + (keyword == null || keyword.isBlank() ? "none" : sha256(normalize(keyword)))
                + ":f" + sha256(filterIdentity(filter))
                + ":top" + topK
                + ":threshold" + Double.toString(threshold);
    }

    private String timeDecayIdentity() {
        RagConfig.TimeDecay decay = ragConfig.getRetrieval().getTimeDecay();
        return (decay == null || !decay.isEnabled()) ? "off"
                : "on-" + decay.getHalfLifeDays() + "-" + decay.getMaxBoost();
    }

    private String relevanceCheckIdentity() {
        RagConfig.RelevanceCheck check = ragConfig.getGeneration().getRelevanceCheck();
        return (check == null || !check.isEnabled()) ? "off"
                : "on-" + check.getMaxCandidates() + "-" + safe(check.getModel());
    }

    private String filterIdentity(Map<String, String> filter) {
        if (filter == null || filter.isEmpty()) {
            return "";
        }
        return filter.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(Collectors.joining("&"));
    }

    // ─── 检索后处理: 元数据过滤 → 重排 → 时效加权 → Top-K ───────────

    /**
     * 生产检索链路：召回候选 → 精细重排 → 时效加权 → 截取 Top-K。
     */
    private List<VectorStore.SearchResult> postProcess(String query,
                                                       List<VectorStore.SearchResult> candidates,
                                                       int topK,
                                                       Map<String, String> filter) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        List<VectorStore.SearchResult> timeFiltered = applyTimeRangeFilter(candidates, filter);
        if (timeFiltered.isEmpty()) {
            return List.of();
        }

        List<VectorStore.SearchResult> ranked;
        Reranker primary = primaryReranker();
        if (primary == null) {
            return timeFiltered.stream()
                    .sorted(Comparator.comparingDouble(VectorStore.SearchResult::score).reversed())
                    .limit(topK)
                    .toList();
        }
        try {
            ranked = primary.rerank(query, timeFiltered, timeFiltered.size());
        } catch (Exception e) {
            Reranker fallback = fallbackReranker();
            log.warn("RAG: reranker '{}' failed, falling back to score reranker: {}",
                    primary.getType(), e.getMessage());
            ranked = fallback == null ? timeFiltered
                    : fallback.rerank(query, timeFiltered, timeFiltered.size());
        }
        ranked = applyTimeDecay(ranked);
        if (relevanceValidator != null) {
            ranked = relevanceValidator.filter(query, ranked);
        }
        return ranked.stream()
                .sorted(Comparator.comparingDouble(VectorStore.SearchResult::score).reversed())
                .limit(topK)
                .toList();
    }

    private List<VectorStore.SearchResult> applyTimeRangeFilter(
            List<VectorStore.SearchResult> results, Map<String, String> filter) {
        if (filter == null) {
            return results;
        }
        LocalDate from = parseDate(filter.get("doc_time_from"));
        LocalDate to = parseDate(filter.get("doc_time_to"));
        if (from == null && to == null) {
            return results;
        }
        return results.stream()
                .filter(result -> {
                    LocalDate docDate = parseMetadataDate(result.metadata());
                    if (docDate == null) {
                        // 无时间元数据的旧 chunk 不误杀，由相似度排序决定。
                        return true;
                    }
                    if (from != null && docDate.isBefore(from)) {
                        return false;
                    }
                    return to == null || !docDate.isAfter(to);
                })
                .toList();
    }

    /**
     * 时效加权：新文档分数小幅增益，规避旧文档压过新版本。
     */
    private List<VectorStore.SearchResult> applyTimeDecay(List<VectorStore.SearchResult> results) {
        RagConfig.TimeDecay decay = ragConfig.getRetrieval().getTimeDecay();
        if (decay == null || !decay.isEnabled() || results == null || results.isEmpty()) {
            return results == null ? List.of() : results;
        }
        double weight = Math.max(0.0, Math.min(0.5, decay.getMaxBoost()));
        double halfLife = Math.max(1.0, decay.getHalfLifeDays());
        LocalDate today = LocalDate.now();
        return results.stream()
                .map(result -> {
                    LocalDate docDate = parseMetadataDate(result.metadata());
                    if (docDate == null) {
                        return result;
                    }
                    double ageDays = ChronoUnit.DAYS.between(docDate, today);
                    double freshness = Math.exp(-Math.log(2.0) * ageDays / halfLife);
                    double score = (1.0 - weight) * result.score() + weight * freshness;
                    return new VectorStore.SearchResult(result.id(), score, result.metadata());
                })
                .toList();
    }

    private Reranker primaryReranker() {
        if (rerankers == null || rerankers.isEmpty()) {
            return null;
        }
        return rerankers.stream()
                .filter(r -> "http".equals(r.getType()) && r.isEnabled())
                .findFirst()
                .orElseGet(() -> rerankers.get(0));
    }

    private Reranker fallbackReranker() {
        if (rerankers == null) {
            return null;
        }
        return rerankers.stream()
                .filter(r -> "score".equals(r.getType()))
                .findFirst()
                .orElse(null);
    }

    private Map<String, String> mergeFilter(Long kbId, Map<String, String> metadataFilter) {
        Map<String, String> filter = new LinkedHashMap<>();
        if (metadataFilter != null) {
            filter.putAll(metadataFilter);
        }
        if (kbId != null) {
            filter.put("kb_id", String.valueOf(kbId));
        }
        return filter;
    }

    /** 时间范围由应用层后过滤，不推给向量库做字符串精确匹配。 */
    private Map<String, String> storeFilter(Map<String, String> filter) {
        return filter.entrySet().stream()
                .filter(entry -> !"doc_time_from".equals(entry.getKey())
                        && !"doc_time_to".equals(entry.getKey()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                        (left, right) -> left, LinkedHashMap::new));
    }

    private int candidateK(int topK) {
        int configured = ragConfig.getRetrieval().getRerank().getCandidateK();
        int k = Math.max(configured, topK);
        return Math.min(ragConfig.getRetrieval().getMaxTopK(), k);
    }

    private LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (RuntimeException ignored) {
            try {
                return LocalDateTime.parse(value.trim()).toLocalDate();
            } catch (RuntimeException ignored2) {
                return null;
            }
        }
    }

    private LocalDate parseMetadataDate(Map<String, String> metadata) {
        if (metadata == null) {
            return null;
        }
        return parseDate(metadata.get("doc_time"));
    }

    private void traceSearch(String mode, Long kbId, String query, Map<String, String> filter,
                             int topK, List<VectorStore.SearchResult> results, long startedAt) {
        if (traceLogger == null) {
            return;
        }
        List<RagTraceLogger.Hit> hits = results == null ? List.of() : results.stream()
                .map(result -> new RagTraceLogger.Hit(
                        result.id(),
                        result.metadata() == null ? null : result.metadata().get("doc_id"),
                        result.metadata() == null ? null : result.metadata().get("doc_title"),
                        result.score()))
                .toList();
        traceLogger.trace(new RagTraceLogger.TraceEvent(
                query, mode, kbId, filter, topK,
                primaryReranker() == null ? "none" : primaryReranker().getModelName(),
                System.currentTimeMillis() - startedAt, hits));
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
     *
     * 生产级约束：
     * - 去重（相同内容只保留最高分）
     * - 每条带可溯源引用（文档名-章节/页码）
     * - 截断到句子边界，控制送入 LLM 的 token
     * - 末尾附强约束指令：仅用参考资料、无内容即拒答、禁止编造
     */
    public String formatResults(List<VectorStore.SearchResult> results) {
        List<VectorStore.SearchResult> deduped = dedupeResults(results);
        if (deduped.isEmpty()) {
            return "";
        }

        StringBuilder sb = new StringBuilder("## 参考资料\n\n");
        for (int i = 0; i < deduped.size(); i++) {
            VectorStore.SearchResult result = deduped.get(i);
            sb.append("[").append(i + 1).append("] ")
                    .append(citation(result))
                    .append("\n> ")
                    .append(truncateAtSentenceBoundary(
                            result.metadata() == null ? "" : result.metadata().getOrDefault("content", ""),
                            600))
                    .append("\n\n");
        }
        sb.append("回答约束：\n")
                .append("1. 严格仅使用上述参考资料回答用户问题；\n")
                .append("2. 参考资料没有的内容，直接回复“知识库未查询到相关信息”，禁止编造；\n")
                .append("3. 输出末尾标注引用来源编号，例如【1】；\n")
                .append("4. 不要使用知识库之外的内部知识作答。\n");
        return sb.toString();
    }

    private List<VectorStore.SearchResult> dedupeResults(List<VectorStore.SearchResult> results) {
        if (results == null || results.isEmpty()) {
            return List.of();
        }
        Set<String> seen = new HashSet<>();
        List<VectorStore.SearchResult> deduped = new ArrayList<>();
        for (VectorStore.SearchResult result : results) {
            String content = result.metadata() == null
                    ? "" : result.metadata().getOrDefault("content", "");
            String key = content.replaceAll("\\s+", "").trim();
            if (key.isEmpty() || seen.add(key)) {
                deduped.add(result);
            }
        }
        return deduped;
    }

    private String citation(VectorStore.SearchResult result) {
        Map<String, String> metadata = result.metadata() == null ? Map.of() : result.metadata();
        String title = metadata.getOrDefault("doc_title", "");
        String fileName = metadata.getOrDefault("file_name", "");
        String docId = metadata.getOrDefault("doc_id", "");
        String name = !title.isBlank() ? title
                : (!fileName.isBlank() ? fileName : ("文档 " + docId));

        StringBuilder sb = new StringBuilder("《").append(name).append("》");
        String section = metadata.getOrDefault("section", "");
        if (!section.isBlank()) {
            sb.append("·").append(section);
        }
        String page = metadata.getOrDefault("page", "");
        if (!page.isBlank()) {
            sb.append("·第").append(page).append("页");
        }
        sb.append("（相关度 ").append(String.format(Locale.ROOT, "%.2f", result.score())).append("）");
        return sb.toString();
    }

    private String truncateAtSentenceBoundary(String content, int maxChars) {
        if (content == null || content.isEmpty()) {
            return "";
        }
        if (content.length() <= maxChars) {
            return content.trim();
        }
        String cut = content.substring(0, maxChars);
        int boundary = Math.max(
                Math.max(cut.lastIndexOf('。'), cut.lastIndexOf('！')),
                Math.max(cut.lastIndexOf('？'), cut.lastIndexOf('.')));
        return (boundary > maxChars / 2 ? cut.substring(0, boundary + 1) : cut).trim() + "...";
    }

    /**
     * 预览分块效果
     */
    public List<TextChunker.TextChunk> previewChunks(String content, String strategy,
                                                      int chunkSize, int overlap) {
        if ("semantic".equals(strategy) && semanticChunker != null) {
            return semanticChunker.chunk(content, chunkSize, overlap);
        }
        return textChunker.chunk(content, strategy, chunkSize, overlap);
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
                "chunk_strategy", ragConfig.getChunk().getStrategy(),
                "chunk_default_size", ragConfig.getChunk().getDefaultSize(),
                "chunk_default_overlap", ragConfig.getChunk().getDefaultOverlap(),
                "retrieval_default_top_k", ragConfig.getRetrieval().getDefaultTopK(),
                "similarity_threshold", ragConfig.getRetrieval().getSimilarityThreshold(),
                "vector_store", ragConfig.getVectorStore(),
                "reranker", primaryReranker() == null ? "none" : primaryReranker().getModelName(),
                "rerank_enabled", ragConfig.getRetrieval().getRerank().isEnabled(),
                "time_decay_enabled", ragConfig.getRetrieval().getTimeDecay().isEnabled()
        ));

        return status;
    }
}
