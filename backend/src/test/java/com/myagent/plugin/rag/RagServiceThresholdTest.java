package com.myagent.plugin.rag;

import com.myagent.config.RagConfig;
import com.myagent.dao.mapper.KnowledgeChunkMapper;
import com.myagent.dao.mapper.KnowledgeDocumentMapper;
import com.myagent.plugin.rag.impl.ScoreReranker;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RagServiceThresholdTest {

    @Test
    void usesConfiguredThresholdWhenRequestDoesNotOverrideIt() {
        RagConfig config = ragConfig(0.7);
        EmbeddingService embeddingService = mock(EmbeddingService.class);
        VectorStore vectorStore = mock(VectorStore.class);
        float[] vector = new float[]{0.1f, 0.2f};
        when(embeddingService.embed("query")).thenReturn(vector);

        RagService service = ragService(config, embeddingService, vectorStore);

        service.searchByKb(42L, "query", 5, null);

        verify(vectorStore).search(eq(vector), eq(5), eq(Map.of("kb_id", "42")), eq(0.7));
    }

    @Test
    void forwardsCustomThresholdToHybridSearchWithoutChangingDefaultConfig() {
        RagConfig config = ragConfig(0.7);
        EmbeddingService embeddingService = mock(EmbeddingService.class);
        VectorStore vectorStore = mock(VectorStore.class);
        float[] vector = new float[]{0.1f, 0.2f};
        when(embeddingService.embed("query")).thenReturn(vector);

        RagService service = ragService(config, embeddingService, vectorStore);

        service.hybridSearch(42L, "query", "keyword", 5, 0.86);

        verify(vectorStore).hybridSearch(eq(vector), eq("keyword"), eq(5),
                eq(Map.of("kb_id", "42")), eq(0.86));
    }

    @Test
    void rejectsThresholdOutsideUnitInterval() {
        RagService service = ragService(ragConfig(0.7), mock(EmbeddingService.class), mock(VectorStore.class));

        assertThatThrownBy(() -> service.resolveSimilarityThreshold(-0.01))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("0 到 1");
        assertThatThrownBy(() -> service.resolveSimilarityThreshold(1.01))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("0 到 1");
        assertThatThrownBy(() -> service.resolveSimilarityThreshold(Double.NaN))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("0 到 1");
    }

    private RagService ragService(RagConfig config, EmbeddingService embeddingService,
                                  VectorStore vectorStore) {
        return new RagService(mock(TextChunker.class), config,
                mock(KnowledgeDocumentMapper.class), mock(KnowledgeChunkMapper.class),
                mock(DocumentCleaner.class), List.of(vectorStore), List.of(embeddingService),
                List.of(new ScoreReranker()));
    }

    private RagConfig ragConfig(double threshold) {
        RagConfig config = new RagConfig();
        config.getRetrieval().setSimilarityThreshold(threshold);
        config.getRetrieval().getRerank().setCandidateK(5);
        return config;
    }
}
