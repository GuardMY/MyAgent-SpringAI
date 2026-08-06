package com.myagent.controller;

import com.myagent.dao.dto.ApiResponse;
import com.myagent.plugin.rag.RagService;
import com.myagent.plugin.rag.VectorStore;
import com.myagent.service.KnowledgeBaseService;
import com.myagent.service.KnowledgeDocumentService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KnowledgeBaseControllerSearchTest {

    @Test
    void forwardsCustomThresholdAndReturnsItsEffectiveValue() {
        RagService ragService = mock(RagService.class);
        List<VectorStore.SearchResult> results = List.of(new VectorStore.SearchResult(
                "doc-1-chunk-0", 0.9, Map.of("content", "matched", "kb_id", "8")));
        when(ragService.resolveSimilarityThreshold(0.82)).thenReturn(0.82);
        when(ragService.searchByKb(8L, "query", 3, 0.82)).thenReturn(results);
        when(ragService.formatResults(results)).thenReturn("context");
        KnowledgeBaseController controller = controller(ragService);

        ApiResponse<Map<String, Object>> response = controller.search(8L, Map.of(
                "query", "query", "topK", 3, "similarityThreshold", 0.82));

        assertThat(response.getData())
                .containsEntry("appliedSimilarityThreshold", 0.82)
                .containsEntry("thresholdSource", "custom")
                .containsEntry("resultCount", 1);
        verify(ragService).searchByKb(8L, "query", 3, 0.82);
    }

    @Test
    void omitsThresholdOverrideWhenItIsNotProvided() {
        RagService ragService = mock(RagService.class);
        when(ragService.resolveSimilarityThreshold(null)).thenReturn(0.7);
        when(ragService.searchByKb(8L, "query", 5, null)).thenReturn(List.of());
        when(ragService.formatResults(List.of())).thenReturn("");
        KnowledgeBaseController controller = controller(ragService);

        ApiResponse<Map<String, Object>> response = controller.search(8L, Map.of("query", "query"));

        assertThat(response.getData())
                .containsEntry("appliedSimilarityThreshold", 0.7)
                .containsEntry("thresholdSource", "default");
        verify(ragService).searchByKb(8L, "query", 5, null);
    }

    @Test
    void rejectsNonNumericThreshold() {
        KnowledgeBaseController controller = controller(mock(RagService.class));

        assertThatThrownBy(() -> controller.search(8L, Map.of(
                "query", "query", "similarityThreshold", "high")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("similarityThreshold 必须是数字");
    }

    private KnowledgeBaseController controller(RagService ragService) {
        return new KnowledgeBaseController(mock(KnowledgeBaseService.class),
                mock(KnowledgeDocumentService.class), ragService);
    }
}
