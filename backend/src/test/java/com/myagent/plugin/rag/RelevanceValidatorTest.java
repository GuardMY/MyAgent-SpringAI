package com.myagent.plugin.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.config.RagConfig;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.core.llm.LlmResponse;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RelevanceValidatorTest {

    @Test
    void keepsOnlyCandidatesMarkedRelevantByLlm() {
        RagConfig config = configWithValidationEnabled();
        LlmClientFactory factory = mock(LlmClientFactory.class);
        BaseLlmClient client = mock(BaseLlmClient.class);
        when(factory.getDefaultClient()).thenReturn(client);
        when(client.getModelName()).thenReturn("test-model");
        when(client.chatSync(any())).thenReturn(LlmResponse.builder()
                .success(true)
                .content("{\"relevant\":[true,false,true]}")
                .build());
        RelevanceValidator validator = new RelevanceValidator(factory, new ObjectMapper(), config);

        List<VectorStore.SearchResult> results = validator.filter("年假", List.of(
                new VectorStore.SearchResult("a", 0.9, Map.of("content", "年假规定")),
                new VectorStore.SearchResult("b", 0.8, Map.of("content", "无关内容")),
                new VectorStore.SearchResult("c", 0.7, Map.of("content", "年假申请"))));

        assertThat(results).extracting(VectorStore.SearchResult::id).containsExactly("a", "c");
    }

    @Test
    void keepsAllCandidatesWhenValidationFails() {
        RagConfig config = configWithValidationEnabled();
        LlmClientFactory factory = mock(LlmClientFactory.class);
        BaseLlmClient client = mock(BaseLlmClient.class);
        when(factory.getDefaultClient()).thenReturn(client);
        when(client.getModelName()).thenReturn("test-model");
        when(client.chatSync(any())).thenReturn(LlmResponse.error("llm unavailable"));
        RelevanceValidator validator = new RelevanceValidator(factory, new ObjectMapper(), config);

        List<VectorStore.SearchResult> candidates = List.of(
                new VectorStore.SearchResult("a", 0.9, Map.of("content", "年假")));

        assertThat(validator.filter("年假", candidates)).hasSize(1);
    }

    @Test
    void skipsLlmCallWhenDisabled() {
        LlmClientFactory factory = mock(LlmClientFactory.class);
        BaseLlmClient client = mock(BaseLlmClient.class);
        when(factory.getDefaultClient()).thenReturn(client);
        RelevanceValidator validator = new RelevanceValidator(factory, new ObjectMapper(),
                new RagConfig());

        validator.filter("年假", List.of(
                new VectorStore.SearchResult("a", 0.9, Map.of("content", "年假"))));

        verify(client, never()).chatSync(any());
    }

    private RagConfig configWithValidationEnabled() {
        RagConfig config = new RagConfig();
        config.getGeneration().getRelevanceCheck().setEnabled(true);
        return config;
    }
}
