package com.myagent.plugin.rag;

import com.myagent.config.CacheConfig;
import com.myagent.config.RagConfig;
import com.myagent.dao.mapper.KnowledgeChunkMapper;
import com.myagent.dao.mapper.KnowledgeDocumentMapper;
import com.myagent.plugin.rag.impl.ScoreReranker;
import org.junit.jupiter.api.Test;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RagServiceCacheTest {

    @Test
    void cachesSearchUntilTheCorpusGenerationChanges() {
        EmbeddingService embeddingService = mock(EmbeddingService.class);
        VectorStore vectorStore = mock(VectorStore.class);
        when(embeddingService.getModelName()).thenReturn("test-embedding");
        when(vectorStore.getStoreName()).thenReturn("test-store");
        when(embeddingService.embed("cache query")).thenReturn(new float[]{0.1f});
        when(vectorStore.search(any(float[].class), anyInt(), any(), any()))
                .thenReturn(List.of(new VectorStore.SearchResult("chunk-1", 0.9,
                        Map.of("content", "cached result"))));

        RagService service = new RagService(mock(TextChunker.class), new RagConfig(),
                mock(KnowledgeDocumentMapper.class), mock(KnowledgeChunkMapper.class),
                mock(DocumentCleaner.class), List.of(vectorStore), List.of(embeddingService),
                List.of(new ScoreReranker()));
        service.setCacheManager(new ConcurrentMapCacheManager(CacheConfig.RAG_SEARCH));
        RagCacheVersionService versions = new RagCacheVersionService();
        service.setCacheVersionService(versions);

        service.search("cache query", 5);
        service.search("cache query", 5);

        verify(embeddingService, times(1)).embed("cache query");
        verify(vectorStore, times(1)).search(any(float[].class), anyInt(), any(), any());

        versions.bump();
        service.search("cache query", 5);

        verify(embeddingService, times(2)).embed("cache query");
        verify(vectorStore, times(2)).search(any(float[].class), anyInt(), any(), any());
    }
}
