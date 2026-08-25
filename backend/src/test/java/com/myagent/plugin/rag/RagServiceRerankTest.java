package com.myagent.plugin.rag;

import com.myagent.config.RagConfig;
import com.myagent.dao.mapper.KnowledgeChunkMapper;
import com.myagent.dao.mapper.KnowledgeDocumentMapper;
import com.myagent.plugin.rag.impl.ScoreReranker;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RagServiceRerankTest {

    @Test
    void fetchesCandidateKThenReturnsTopKAfterRerank() {
        RagConfig config = new RagConfig();
        config.getRetrieval().getRerank().setCandidateK(10);
        EmbeddingService embedding = mock(EmbeddingService.class);
        VectorStore store = mock(VectorStore.class);
        when(embedding.embed("q")).thenReturn(new float[]{1f});
        when(store.search(any(float[].class), eq(10), any(), any())).thenReturn(
                List.of(new VectorStore.SearchResult("a", 0.9, Map.of("content", "A")),
                        new VectorStore.SearchResult("b", 0.8, Map.of("content", "B")),
                        new VectorStore.SearchResult("c", 0.7, Map.of("content", "C"))));
        Reranker reranker = mock(Reranker.class);
        when(reranker.getType()).thenReturn("http");
        when(reranker.isEnabled()).thenReturn(true);
        when(reranker.getModelName()).thenReturn("test-rerank");
        when(reranker.rerank(eq("q"), anyList(), eq(3))).thenReturn(
                List.of(new VectorStore.SearchResult("c", 0.99, Map.of("content", "C")),
                        new VectorStore.SearchResult("a", 0.5, Map.of("content", "A"))));

        RagService service = ragService(config, store, embedding, List.of(reranker));

        List<VectorStore.SearchResult> results = service.search("q", 2);

        assertThat(results).extracting(VectorStore.SearchResult::id).containsExactly("c", "a");
        verify(reranker).rerank(eq("q"), anyList(), eq(3));
    }

    @Test
    void fallsBackToScoreRerankerWhenHttpRerankerFails() {
        Reranker brokenHttp = mock(Reranker.class);
        when(brokenHttp.getType()).thenReturn("http");
        when(brokenHttp.isEnabled()).thenReturn(true);
        when(brokenHttp.getModelName()).thenReturn("broken");
        when(brokenHttp.rerank(any(String.class), anyList(), anyInt()))
                .thenThrow(new RuntimeException("rerank service unavailable"));

        RagConfig config = new RagConfig();
        config.getRetrieval().getRerank().setCandidateK(5);
        EmbeddingService embedding = mock(EmbeddingService.class);
        VectorStore store = mock(VectorStore.class);
        when(embedding.embed("年假")).thenReturn(new float[]{1f});
        when(store.search(any(float[].class), eq(5), any(), any())).thenReturn(
                List.of(new VectorStore.SearchResult("chunk-1", 0.6,
                        Map.of("content", "员工年假休5天"))));

        RagService service = ragService(config, store, embedding,
                List.of(brokenHttp, new ScoreReranker()));

        List<VectorStore.SearchResult> results = service.search("年假", 5);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).id()).isEqualTo("chunk-1");
        assertThat(results.get(0).score()).isGreaterThan(0.6);
    }

    @Test
    void timeRangeFilterDropsOutdatedChunksButKeepsChunksWithoutTimeMetadata() {
        RagConfig config = new RagConfig();
        config.getRetrieval().getRerank().setCandidateK(10);
        EmbeddingService embedding = mock(EmbeddingService.class);
        VectorStore store = mock(VectorStore.class);
        when(embedding.embed("q")).thenReturn(new float[]{1f});
        when(store.search(any(float[].class), eq(10), any(), any())).thenReturn(
                List.of(new VectorStore.SearchResult("old", 0.9,
                                Map.of("content", "旧版制度", "doc_time", "2020-01-01T00:00:00")),
                        new VectorStore.SearchResult("new", 0.8,
                                Map.of("content", "新版制度", "doc_time", "2026-01-01T00:00:00")),
                        new VectorStore.SearchResult("no-time", 0.7,
                                Map.of("content", "无时间标签"))));

        RagService service = ragService(config, store, embedding, List.of(new ScoreReranker()));

        List<VectorStore.SearchResult> results = service.search(
                "q", 5, null, Map.of("doc_time_from", "2023-01-01"));

        assertThat(results).extracting(VectorStore.SearchResult::id)
                .containsExactlyInAnyOrder("new", "no-time");
        // 时间范围由应用层后过滤，不推给向量库。
        verify(store).search(any(float[].class), eq(10), eq(Map.of()), any());
    }

    @Test
    void timeDecayPrefersRecentDocumentsWhenEnabled() {
        RagConfig config = new RagConfig();
        config.getRetrieval().getRerank().setCandidateK(5);
        config.getRetrieval().getTimeDecay().setEnabled(true);
        config.getRetrieval().getTimeDecay().setHalfLifeDays(365);
        config.getRetrieval().getTimeDecay().setMaxBoost(0.5);
        EmbeddingService embedding = mock(EmbeddingService.class);
        VectorStore store = mock(VectorStore.class);
        when(embedding.embed("q")).thenReturn(new float[]{1f});
        when(store.search(any(float[].class), eq(5), any(), any())).thenReturn(
                List.of(new VectorStore.SearchResult("old", 0.9,
                                Map.of("content", "旧版", "doc_time", "2020-01-01")),
                        new VectorStore.SearchResult("recent", 0.8,
                                Map.of("content", "新版", "doc_time", "2026-01-01"))));

        RagService service = ragService(config, store, embedding, List.of(new ScoreReranker()));

        List<VectorStore.SearchResult> results = service.search("q", 5);

        assertThat(results).extracting(VectorStore.SearchResult::id)
                .containsExactly("recent", "old");
    }

    @Test
    void appliesRelevanceValidatorAfterRerankBeforeTopK() {
        RagConfig config = new RagConfig();
        config.getRetrieval().getRerank().setCandidateK(5);
        EmbeddingService embedding = mock(EmbeddingService.class);
        VectorStore store = mock(VectorStore.class);
        when(embedding.embed("q")).thenReturn(new float[]{1f});
        when(store.search(any(float[].class), eq(5), any(), any())).thenReturn(
                List.of(new VectorStore.SearchResult("a", 0.9, Map.of("content", "A")),
                        new VectorStore.SearchResult("b", 0.8, Map.of("content", "B"))));
        RelevanceValidator validator = mock(RelevanceValidator.class);
        when(validator.filter(eq("q"), anyList())).thenReturn(
                List.of(new VectorStore.SearchResult("b", 0.8, Map.of("content", "B"))));

        RagService service = ragService(config, store, embedding, List.of(new ScoreReranker()));
        service.setRelevanceValidator(validator);

        List<VectorStore.SearchResult> results = service.search("q", 5);

        assertThat(results).extracting(VectorStore.SearchResult::id).containsExactly("b");
    }

    private RagService ragService(RagConfig config, VectorStore store,
                                  EmbeddingService embedding, List<Reranker> rerankers) {
        return new RagService(mock(TextChunker.class), config,
                mock(KnowledgeDocumentMapper.class), mock(KnowledgeChunkMapper.class),
                mock(DocumentCleaner.class), List.of(store), List.of(embedding), rerankers);
    }
}
