package com.myagent.plugin.rag;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SemanticChunkerTest {

    private final TextChunker textChunker = new TextChunker();

    @Test
    void cutsAtLowestSimilarityBoundaryWithinSizeWindow() {
        String s1 = "甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲。";
        String s2 = "乙乙乙乙乙乙乙乙乙乙乙乙乙乙乙乙乙乙乙乙。";
        String s3 = "丙丙丙丙丙丙丙丙丙丙丙丙丙丙丙丙丙丙丙丙。";
        String s4 = "丁丁丁丁丁丁丁丁丁丁丁丁丁丁丁丁丁丁丁丁。";
        EmbeddingService embedding = embeddingService(Map.of(
                s1, new float[]{1f, 0f},
                s2, new float[]{0.9f, 0.1f},
                s3, new float[]{0f, 1f},
                s4, new float[]{0.1f, 0.9f}));

        SemanticChunker chunker = new SemanticChunker(textChunker, embedding);

        List<TextChunker.TextChunk> chunks = chunker.chunk(
                s1 + s2 + s3 + s4, 45, 0);

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).content()).contains(s1).contains(s2).doesNotContain(s3);
        assertThat(chunks.get(1).content()).contains(s3).contains(s4).doesNotContain(s2);
    }

    @Test
    void shortTextStaysInOneChunkWithoutEmbeddingCalls() {
        EmbeddingService embedding = mock(EmbeddingService.class);
        SemanticChunker chunker = new SemanticChunker(textChunker, embedding);

        List<TextChunker.TextChunk> chunks = chunker.chunk("短文本。", 500, 20);

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).content()).isEqualTo("短文本。");
    }

    @Test
    void overlappedChunksCarryTailOfPreviousSegment() {
        String s1 = "甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲。";
        String s2 = "乙乙乙乙乙乙乙乙乙乙乙乙乙乙乙乙乙乙乙乙。";
        String s3 = "丙丙丙丙丙丙丙丙丙丙丙丙丙丙丙丙丙丙丙丙。";
        EmbeddingService embedding = embeddingService(Map.of(
                s1, new float[]{1f, 0f},
                s2, new float[]{0.9f, 0.1f},
                s3, new float[]{0f, 1f}));
        SemanticChunker chunker = new SemanticChunker(textChunker, embedding);

        List<TextChunker.TextChunk> chunks = chunker.chunk(s1 + s2 + s3, 45, 5);

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(1).content()).startsWith(chunks.get(0).content()
                .substring(chunks.get(0).content().length() - 5));
    }

    private EmbeddingService embeddingService(Map<String, float[]> vectors) {
        EmbeddingService embedding = mock(EmbeddingService.class);
        when(embedding.embedBatch(anyList())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            List<String> texts = (List<String>) invocation.getArgument(0);
            return texts.stream().map(vectors::get).toList();
        });
        return embedding;
    }
}
