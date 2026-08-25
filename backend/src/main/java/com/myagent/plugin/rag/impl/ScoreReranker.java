package com.myagent.plugin.rag.impl;

import com.myagent.plugin.rag.Reranker;
import com.myagent.plugin.rag.VectorStore;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 本地打分重排器 — 无网络依赖的兜底实现。
 *
 * 融合向量分数与查询关键词覆盖度（精确词/编号/专有名词），
 * 在没有 cross-encoder 服务时也能对候选做一次精细化排序。
 */
@Component
public class ScoreReranker implements Reranker {

    private static final double VECTOR_WEIGHT = 0.7;
    private static final double KEYWORD_WEIGHT = 0.3;

    @Override
    public List<VectorStore.SearchResult> rerank(String query,
                                                 List<VectorStore.SearchResult> candidates,
                                                 int topK) {
        if (candidates == null || candidates.isEmpty() || topK <= 0) {
            return List.of();
        }
        return candidates.stream()
                .map(result -> new VectorStore.SearchResult(
                        result.id(),
                        combinedScore(result, query),
                        result.metadata()))
                .sorted(Comparator.comparingDouble(VectorStore.SearchResult::score).reversed())
                .limit(topK)
                .toList();
    }

    @Override
    public String getType() {
        return "score";
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    @Override
    public String getModelName() {
        return "score-keyword-fusion";
    }

    private double combinedScore(VectorStore.SearchResult result, String query) {
        double vectorScore = clamp(result.score());
        double keywordScore = keywordScore(
                result.metadata() == null ? "" : result.metadata().getOrDefault("content", ""),
                query);
        return VECTOR_WEIGHT * vectorScore + KEYWORD_WEIGHT * keywordScore;
    }

    /**
     * 轻量关键词覆盖度：短语命中为满分，否则按词命中比例。
     * 与 Qdrant 混合检索的互补思路一致，专门兜底精确词、编号、法条。
     */
    private double keywordScore(String content, String query) {
        String normalizedContent = content == null ? "" : content.toLowerCase(Locale.ROOT);
        String phrase = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (normalizedContent.isBlank() || phrase.isBlank()) {
            return 0.0;
        }
        if (normalizedContent.contains(phrase)) {
            return 1.0;
        }
        String[] words = phrase.split("\\s+");
        int matched = 0;
        int total = 0;
        for (String word : words) {
            if (!word.isBlank()) {
                total++;
                if (normalizedContent.contains(word)) {
                    matched++;
                }
            }
        }
        return total == 0 ? 0.0 : (double) matched / total;
    }

    private double clamp(double score) {
        if (!Double.isFinite(score)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, score));
    }
}
