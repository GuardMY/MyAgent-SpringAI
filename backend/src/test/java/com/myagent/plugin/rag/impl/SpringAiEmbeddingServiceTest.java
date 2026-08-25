package com.myagent.plugin.rag.impl;

import com.myagent.config.RagConfig;
import com.myagent.config.RestClientConfig;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class SpringAiEmbeddingServiceTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(EmbeddingServiceTestConfiguration.class)
            .withPropertyValues(
                    "myagent.rag.embedding.provider=openai-compatible",
                    "myagent.rag.embedding.model=test-embedding",
                    "myagent.rag.embedding.dimension=1");

    @Test
    void createsEmbeddingServiceInASpringContext() {
        contextRunner.run(context -> assertThat(context).hasSingleBean(SpringAiEmbeddingService.class));
    }

    @Test
    void splitsLargeEmbeddingRequestsAtTheConfiguredBatchSize() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        URI endpoint = URI.create("https://embedding.example/v1/embeddings");
        server.expect(ExpectedCount.once(), requestTo(endpoint))
                .andExpect(jsonPath("$.input.length()").value(10))
                .andRespond(withSuccess(embeddingResponse(0, 10), MediaType.APPLICATION_JSON));
        server.expect(ExpectedCount.once(), requestTo(endpoint))
                .andExpect(jsonPath("$.input.length()").value(4))
                .andRespond(withSuccess(embeddingResponse(10, 4), MediaType.APPLICATION_JSON));

        SpringAiEmbeddingService service = new SpringAiEmbeddingService(
                ragConfig(1, 10), builder.build(), endpoint);

        List<float[]> vectors = service.embedBatch(IntStream.range(0, 14)
                .mapToObj(index -> "chunk-" + index)
                .toList());

        assertThat(vectors).hasSize(14);
        assertThat(vectors.stream().map(vector -> vector[0]).toList())
                .containsExactlyElementsOf(IntStream.range(0, 14)
                        .mapToObj(index -> (float) index)
                        .toList());
        server.verify();
    }

    @Test
    void rejectsNonPositiveEmbeddingBatchSize() {
        SpringAiEmbeddingService service = new SpringAiEmbeddingService(
                ragConfig(1, 0), RestClient.create(), URI.create("https://embedding.example/v1/embeddings"));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.embedBatch(List.of("chunk")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Embedding batch size must be greater than zero");
    }

    @Test
    void cachesRepeatedQueryEmbeddingsWithoutSendingTheTextAsACacheKey() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        URI endpoint = URI.create("https://embedding.example/v1/embeddings");
        server.expect(ExpectedCount.once(), requestTo(endpoint))
                .andRespond(withSuccess(embeddingResponse(0, 1), MediaType.APPLICATION_JSON));

        SpringAiEmbeddingService service = new SpringAiEmbeddingService(
                ragConfig(1, 10), builder.build(), endpoint);
        service.setCacheManager(new ConcurrentMapCacheManager("embeddingQuery", "embeddingChunk"));

        assertThat(service.embed("sensitive query")).containsExactly(0f);
        assertThat(service.embed("sensitive query")).containsExactly(0f);

        server.verify();
    }

    private RagConfig ragConfig(int dimension, int batchSize) {
        RagConfig config = new RagConfig();
        config.getEmbedding().setModel("test-embedding");
        config.getEmbedding().setDimension(dimension);
        config.getEmbedding().setBatchSize(batchSize);
        return config;
    }

    private String embeddingResponse(int offset, int count) {
        String data = IntStream.range(offset, offset + count)
                .mapToObj(index -> "{\"index\":" + (index - offset)
                        + ",\"embedding\":[" + index + "]}")
                .collect(java.util.stream.Collectors.joining(","));
        return "{\"data\":[" + data + "]}";
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(RagConfig.class)
    @Import({SpringAiEmbeddingService.class, RestClientConfig.class})
    static class EmbeddingServiceTestConfiguration {
    }
}
