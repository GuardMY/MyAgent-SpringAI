package com.myagent.plugin.rag;

import java.util.List;

/**
 * 检索结果重排器。
 *
 * 生产链路：向量/混合检索召回 Top-N 候选 → cross-encoder 精细重排 →
 * 截取 Top-K 送入 LLM。实现可以是本地打分（score）或 HTTP cross-encoder（http）。
 */
public interface Reranker {

    /**
     * 对候选结果按 query 相关性重排，返回新的带分结果。
     *
     * @param query      原始查询
     * @param candidates 召回候选
     * @param topK       最多返回条数
     */
    List<VectorStore.SearchResult> rerank(String query, List<VectorStore.SearchResult> candidates,
                                          int topK);

    /** 重排器类型标识：score | http */
    String getType();

    /** 该重排器是否可用（配置完整） */
    boolean isEnabled();

    /** 重排器名称，用于日志与缓存键 */
    String getModelName();
}
