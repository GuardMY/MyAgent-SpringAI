package com.myagent.plugin.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.config.RagConfig;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.core.llm.LlmResponse;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class QueryPreprocessorTest {

    @Test
    void returnsOriginalQueryWhenRewriteIsDisabled() {
        LlmClientFactory factory = mock(LlmClientFactory.class);
        QueryPreprocessor preprocessor = preprocessor(new RagConfig(), factory, mockClient(factory));

        assertThat(preprocessor.rewrite("它怎么申请？")).isEqualTo("它怎么申请？");
        verify(factory, never()).getDefaultClient();
    }

    @Test
    void rewritesQueryThroughLlmWhenEnabled() {
        RagConfig config = new RagConfig();
        config.getQuery().setRewriteEnabled(true);
        LlmClientFactory factory = mock(LlmClientFactory.class);
        BaseLlmClient client = mockClient(factory);
        when(client.chatSync(any())).thenReturn(LlmResponse.builder()
                .success(true)
                .content("年假申请流程")
                .build());
        QueryPreprocessor preprocessor = preprocessor(config, factory, client);

        assertThat(preprocessor.rewrite("它怎么申请？")).isEqualTo("年假申请流程");
    }

    @Test
    void parsesDecomposedSubQueries() {
        RagConfig config = new RagConfig();
        config.getQuery().setDecomposeEnabled(true);
        LlmClientFactory factory = mock(LlmClientFactory.class);
        BaseLlmClient client = mockClient(factory);
        when(client.chatSync(any())).thenReturn(LlmResponse.builder()
                .success(true)
                .content("[\"年假天数\", \"年假申请流程\"]")
                .build());
        QueryPreprocessor preprocessor = preprocessor(config, factory, client);

        assertThat(preprocessor.decompose("对比年假天数和申请流程")).containsExactly(
                "年假天数", "年假申请流程");
    }

    @Test
    void fallsBackToOriginalQueryWhenLlmOutputIsNotJson() {
        RagConfig config = new RagConfig();
        config.getQuery().setDecomposeEnabled(true);
        LlmClientFactory factory = mock(LlmClientFactory.class);
        BaseLlmClient client = mockClient(factory);
        when(client.chatSync(any())).thenReturn(LlmResponse.builder()
                .success(true)
                .content("抱歉我无法解析")
                .build());
        QueryPreprocessor preprocessor = preprocessor(config, factory, client);

        assertThat(preprocessor.decompose("原问题")).containsExactly("原问题");
    }

    private QueryPreprocessor preprocessor(RagConfig config, LlmClientFactory factory,
                                           BaseLlmClient client) {
        when(factory.getDefaultClient()).thenReturn(client);
        when(client.getModelName()).thenReturn("test-model");
        return new QueryPreprocessor(factory, new ObjectMapper(), config);
    }

    private BaseLlmClient mockClient(LlmClientFactory factory) {
        BaseLlmClient client = mock(BaseLlmClient.class);
        when(factory.getDefaultClient()).thenReturn(client);
        return client;
    }
}
