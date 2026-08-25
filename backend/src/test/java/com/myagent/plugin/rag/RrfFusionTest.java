package com.myagent.plugin.rag;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RrfFusionTest {

    @Test
    void ranksItemsPresentInMultipleRoutesFirst() {
        List<VectorStore.SearchResult> routeA = List.of(
                new VectorStore.SearchResult("a", 0.9, Map.of("content", "A")),
                new VectorStore.SearchResult("b", 0.8, Map.of("content", "B")));
        List<VectorStore.SearchResult> routeB = List.of(
                new VectorStore.SearchResult("b", 0.7, Map.of("content", "B")),
                new VectorStore.SearchResult("c", 0.6, Map.of("content", "C")));

        List<VectorStore.SearchResult> merged = RrfFusion.merge(List.of(routeA, routeB), 3);

        assertThat(merged).extracting(VectorStore.SearchResult::id).containsExactly("b", "a", "c");
        assertThat(merged.get(0).score()).isGreaterThan(merged.get(1).score());
    }
}
