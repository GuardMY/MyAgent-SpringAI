package com.myagent.plugin.rag;

import com.myagent.dao.entity.KnowledgeChunk;
import com.myagent.dao.entity.KnowledgeDocument;
import com.myagent.dao.mapper.KnowledgeChunkMapper;
import com.myagent.dao.mapper.KnowledgeDocumentMapper;
import com.myagent.config.RagConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;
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
    // （当 Redis Stack 和 Embedding 未配置时，这些字段为 null）
    private final List<VectorStore> vectorStores;
    private final List<EmbeddingService> embeddingServices;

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

        // 2. 向量化 + 入库
        for (TextChunker.TextChunk chunk : chunks) {
            float[] vector = embedder.embed(chunk.content());
            Map<String, String> chunkMetadata = new HashMap<>(metadata);
            chunkMetadata.put("content", chunk.content());
            chunkMetadata.put("chunk_id", chunk.id());
            chunkMetadata.put("chunk_index", String.valueOf(chunk.index()));
            store.insert(chunk.id(), vector, chunkMetadata);
        }

        return chunks.size();
    }

    /**
     * 全局语义检索
     */
    public List<VectorStore.SearchResult> search(String query, int topK) {
        EmbeddingService embedder = getEmbeddingService();
        VectorStore store = getVectorStore();

        if (embedder == null || store == null) {
            log.debug("RAG: Not ready for search");
            return List.of();
        }

        float[] queryVector = embedder.embed(query);
        return store.search(queryVector, topK, null);
    }

    /**
     * 按知识库进行语义检索
     *
     * @param kbId  知识库ID (用于过滤)
     * @param query 查询文本
     * @param topK  返回Top-K结果
     */
    public List<VectorStore.SearchResult> searchByKb(Long kbId, String query, int topK) {
        EmbeddingService embedder = getEmbeddingService();
        VectorStore store = getVectorStore();

        if (embedder == null || store == null) {
            log.debug("RAG: Not ready for search");
            return List.of();
        }

        Map<String, String> filter = Map.of("kb_id", String.valueOf(kbId));
        float[] queryVector = embedder.embed(query);
        return store.search(queryVector, topK, filter);
    }

    /**
     * 混合检索 (向量 + 关键词)
     */
    public List<VectorStore.SearchResult> hybridSearch(Long kbId, String query, String keyword, int topK) {
        EmbeddingService embedder = getEmbeddingService();
        VectorStore store = getVectorStore();

        if (embedder == null || store == null) {
            return List.of();
        }

        Map<String, String> filter = kbId != null
                ? Map.of("kb_id", String.valueOf(kbId))
                : null;
        float[] queryVector = embedder.embed(query);

        if (keyword != null && !keyword.isBlank()) {
            return store.hybridSearch(queryVector, keyword, topK, filter);
        }
        return store.search(queryVector, topK, filter);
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
                "similarity_threshold", ragConfig.getRetrieval().getSimilarityThreshold()
        ));

        return status;
    }
}
