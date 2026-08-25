package com.myagent.plugin.rag;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 多路召回结果融合 — Reciprocal Rank Fusion (RRF)。
 *
 * 对每个子查询/路线的排序结果按 rank 贡献分数（1/(60+rank)），
 * 相同 chunk 跨路线累加，最终按融合分取 Top-K。成熟检索系统的标准做法。
 */
public final class RrfFusion {

    private static final int K = 60;

    private RrfFusion() {
    }

    public static List<VectorStore.SearchResult> merge(
            List<List<VectorStore.SearchResult>> rankedLists, int topK) {
        Map<String, Double> fusedScores = new LinkedHashMap<>();
        Map<String, VectorStore.SearchResult> byId = new LinkedHashMap<>();

        for (List<VectorStore.SearchResult> ranked : rankedLists) {
            if (ranked == null) {
                continue;
            }
            for (int rank = 0; rank < ranked.size(); rank++) {
                VectorStore.SearchResult result = ranked.get(rank);
                if (result == null || result.id() == null) {
                    continue;
                }
                byId.putIfAbsent(result.id(), result);
                fusedScores.merge(result.id(), 1.0 / (K + rank + 1), Double::sum);
            }
        }

        List<VectorStore.SearchResult> merged = new ArrayList<>();
        byId.entrySet().stream()
                .sorted(Comparator.comparingDouble(entry -> -fusedScores.get(entry.getKey())))
                .limit(Math.max(0, topK))
                .forEach(entry -> merged.add(new VectorStore.SearchResult(
                        entry.getKey(),
                        fusedScores.get(entry.getKey()),
                        entry.getValue().metadata())));
        return merged;
    }
}
