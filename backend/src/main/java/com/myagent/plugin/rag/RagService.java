package com.myagent.plugin.rag;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * RAG检索增强服务 — 预留扩展
 *
 * 完整RAG流程：
 * 1. 文档解析 (DocumentParser)
 * 2. 文本分块 (TextChunker)
 * 3. 向量嵌入 (EmbeddingService)
 * 4. 向量入库 (VectorStore)
 * 5. 语义检索 (VectorStore.search)
 * 6. 结果融合 (formatResults)
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RagService {

    private final TextChunker textChunker;
    private final List<VectorStore> vectorStores;        // 预留: 自动注入所有VectorStore实现
    private final List<EmbeddingService> embeddingServices; // 预留: 自动注入所有EmbeddingService实现

    /**
     * 索引文档 (完整管线: 解析 → 分块 → 向量化 → 入库)
     * @param content  文档内容
     * @param metadata 文档元数据
     * @param chunkSize 分块大小(字符数)
     * @param overlap   分块重叠(字符数)
     * @return 索引的分块数量
     */
    public int indexDocument(String content, Map<String, String> metadata,
                              int chunkSize, int overlap) {
        if (content == null || content.isBlank()) {
            return 0;
        }

        // 1. 文本分块
        List<TextChunker.TextChunk> chunks = textChunker.fixedSizeChunk(content, chunkSize, overlap);
        log.info("RAG: Document chunked into {} pieces (chunkSize={}, overlap={})",
                chunks.size(), chunkSize, overlap);

        // 2. 向量化 + 入库 (预留: 需要实际的EmbeddingService和VectorStore实现)
        if (!embeddingServices.isEmpty() && !vectorStores.isEmpty()) {
            EmbeddingService embedder = embeddingServices.get(0);
            VectorStore store = vectorStores.get(0);

            for (TextChunker.TextChunk chunk : chunks) {
                float[] vector = embedder.embed(chunk.content());
                Map<String, String> chunkMetadata = new java.util.HashMap<>(metadata);
                chunkMetadata.put("chunk_id", chunk.id());
                chunkMetadata.put("chunk_index", String.valueOf(chunk.index()));
                store.insert(chunk.id(), vector, chunkMetadata);
            }
        } else {
            log.debug("RAG: No EmbeddingService/VectorStore beans found, skipping vectorization");
        }

        return chunks.size();
    }

    /**
     * 语义检索
     * @param query 查询文本
     * @param topK  返回Top-K结果
     * @return 检索到的文档片段
     */
    public List<VectorStore.SearchResult> search(String query, int topK) {
        if (!embeddingServices.isEmpty() && !vectorStores.isEmpty()) {
            EmbeddingService embedder = embeddingServices.get(0);
            VectorStore store = vectorStores.get(0);

            float[] queryVector = embedder.embed(query);
            return store.search(queryVector, topK, null);
        }

        log.debug("RAG: No embedding/vector services available for search");
        return List.of();
    }

    /**
     * 混合检索 (向量 + 关键词)
     */
    public List<VectorStore.SearchResult> hybridSearch(String query, String keyword, int topK) {
        if (!embeddingServices.isEmpty() && !vectorStores.isEmpty()) {
            EmbeddingService embedder = embeddingServices.get(0);
            VectorStore store = vectorStores.get(0);

            float[] queryVector = embedder.embed(query);
            return store.hybridSearch(queryVector, keyword, topK);
        }
        return List.of();
    }

    /**
     * 将检索结果格式化为上下文文本
     */
    public String formatResults(List<VectorStore.SearchResult> results) {
        if (results == null || results.isEmpty()) {
            return "";
        }

        StringBuilder sb = new StringBuilder("## 相关文档片段\n\n");
        for (int i = 0; i < results.size(); i++) {
            VectorStore.SearchResult result = results.get(i);
            sb.append("**片段").append(i + 1).append("**")
                    .append(" (相关度: ").append(String.format("%.2f", result.score())).append(")")
                    .append("\n> ");

            String content = result.metadata() != null
                    ? result.metadata().getOrDefault("content", "")
                    : "";
            // 截取前500字符
            if (content.length() > 500) {
                content = content.substring(0, 500) + "...";
            }
            sb.append(content).append("\n\n");
        }
        return sb.toString();
    }

    /**
     * 分块并返回文本块 (不进行向量化)
     * 用于预览分块效果
     */
    public List<TextChunker.TextChunk> previewChunks(String content, int chunkSize, int overlap) {
        return textChunker.fixedSizeChunk(content, chunkSize, overlap);
    }

    /**
     * 获取RAG状态信息
     */
    public Map<String, Object> getRagStatus() {
        return Map.of(
                "embedding_services", embeddingServices.size(),
                "vector_stores", vectorStores.size(),
                "ready", !embeddingServices.isEmpty() && !vectorStores.isEmpty()
        );
    }
}
