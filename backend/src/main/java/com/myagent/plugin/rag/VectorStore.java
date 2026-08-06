package com.myagent.plugin.rag;

import java.util.List;
import java.util.Map;

/**
 * 向量数据库接口 — 预留扩展
 *
 * 支持多种向量数据库后端：
 * - Milvus / Zilliz
 * - Qdrant
 * - Weaviate
 * - pgvector (PostgreSQL)
 * - Chroma
 * - Elasticsearch
 */
public interface VectorStore {

    /**
     * 插入向量记录
     * @param id       唯一标识
     * @param vector   向量
     * @param metadata 元数据 (文本内容、来源等)
     */
    void insert(String id, float[] vector, Map<String, String> metadata);

    /**
     * 批量插入向量记录
     * @param records 记录列表
     */
    void batchInsert(List<VectorRecord> records);

    /**
     * 语义相似度检索
     * @param queryVector 查询向量
     * @param topK        返回Top-K结果
     * @param filter      过滤条件 (可选)
     * @return 相似度最高的K条记录
     */
    List<SearchResult> search(float[] queryVector, int topK, Map<String, String> filter);

    /**
     * Semantic search with a per-request similarity threshold.
     *
     * Implementations that can push the filter down to their database should
     * override this method. The fallback keeps existing stores compatible and
     * filters normalized similarity scores in the application.
     */
    default List<SearchResult> search(float[] queryVector, int topK, Map<String, String> filter,
                                      Double similarityThreshold) {
        return filterBySimilarityThreshold(search(queryVector, topK, filter), similarityThreshold);
    }

    /**
     * 混合检索 (向量相似度 + 关键词匹配)
     * @param queryVector 查询向量
     * @param keyword     关键词
     * @param topK        返回Top-K结果
     * @return 融合排序后的结果
     */
    List<SearchResult> hybridSearch(float[] queryVector, String keyword, int topK);

    /**
     * Hybrid search with metadata filtering.
     *
     * The default preserves compatibility for existing VectorStore implementations.
     */
    default List<SearchResult> hybridSearch(float[] queryVector, String keyword, int topK,
                                            Map<String, String> filter) {
        return hybridSearch(queryVector, keyword, topK);
    }

    /**
     * Hybrid search with a per-request similarity threshold.
     */
    default List<SearchResult> hybridSearch(float[] queryVector, String keyword, int topK,
                                            Map<String, String> filter,
                                            Double similarityThreshold) {
        return filterBySimilarityThreshold(hybridSearch(queryVector, keyword, topK, filter),
                similarityThreshold);
    }

    /**
     * 删除向量记录
     * @param id 记录ID
     */
    void delete(String id);

    /**
     * 删除集合中的所有记录
     */
    void clear();

    /**
     * 获取集合中的记录总数
     */
    long count();

    /**
     * 获取存储后端名称
     */
    String getStoreName();

    /**
     * 向量记录
     */
    record VectorRecord(String id, float[] vector, Map<String, String> metadata) {}

    /**
     * 检索结果
     */
    record SearchResult(String id, double score, Map<String, String> metadata) {}

    private static List<SearchResult> filterBySimilarityThreshold(List<SearchResult> results,
                                                                    Double similarityThreshold) {
        if (results == null || results.isEmpty() || similarityThreshold == null) {
            return results == null ? List.of() : results;
        }
        return results.stream()
                .filter(result -> result.score() >= similarityThreshold)
                .toList();
    }
}
