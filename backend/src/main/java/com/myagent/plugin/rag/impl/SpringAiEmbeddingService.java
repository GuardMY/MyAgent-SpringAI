package com.myagent.plugin.rag.impl;

import com.myagent.config.RagConfig;
import com.myagent.plugin.rag.EmbeddingService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * OpenAI-compatible embedding service.
 *
 * The embedding endpoint is deliberately configured independently of the chat
 * client because production deployments commonly use different providers.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "myagent.rag.embedding.provider")
public class SpringAiEmbeddingService implements EmbeddingService {

    private final RestClient restClient;
    private final RagConfig ragConfig;
    private final URI embeddingEndpoint;

    @Autowired
    public SpringAiEmbeddingService(
            RagConfig ragConfig,
            @Value("${spring.ai.openai.embedding.api-key:${DEEPSEEK_API_KEY:}}") String apiKey,
            @Value("${spring.ai.openai.embedding.base-url:https://api.openai.com}") String baseUrl,
            @Value("${spring.ai.openai.embedding.embeddings-path:/v1/embeddings}") String embeddingsPath) {
        this(ragConfig, createRestClient(apiKey), buildEndpoint(baseUrl, embeddingsPath));
    }

    SpringAiEmbeddingService(RagConfig ragConfig, RestClient restClient, URI embeddingEndpoint) {
        this.ragConfig = ragConfig;
        this.embeddingEndpoint = embeddingEndpoint;
        this.restClient = restClient;

        log.info("SpringAiEmbeddingService: initialized with model={}, dimension={}, endpoint={}",
                getModelName(), getDimension(), embeddingEndpoint);
    }

    @Override
    public float[] embed(String text) {
        if (text == null || text.isBlank()) {
            return new float[getDimension()];
        }
        return embedBatch(List.of(text)).get(0);
    }

    @Override
    public List<float[]> embedBatch(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }

        int batchSize = ragConfig.getEmbedding().getBatchSize();
        if (batchSize < 1) {
            throw new IllegalStateException("Embedding batch size must be greater than zero");
        }

        try {
            List<float[]> vectors = new ArrayList<>(texts.size());
            for (int start = 0; start < texts.size(); start += batchSize) {
                int end = Math.min(start + batchSize, texts.size());
                vectors.addAll(embedRequest(texts.subList(start, end)));
            }
            return vectors;
        } catch (Exception e) {
            log.error("Embedding request failed for {} input(s): {}", texts.size(), e.getMessage());
            throw new RuntimeException("Embedding failed: " + e.getMessage(), e);
        }
    }

    private List<float[]> embedRequest(List<String> texts) {
        EmbeddingResponse response = restClient.post()
                .uri(embeddingEndpoint)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new EmbeddingRequest(getModelName(), texts))
                .retrieve()
                .body(EmbeddingResponse.class);

        if (response == null || response.data() == null || response.data().size() != texts.size()) {
            int actualSize = response == null || response.data() == null ? 0 : response.data().size();
            throw new IllegalStateException("Embedding response count mismatch: expected "
                    + texts.size() + ", got " + actualSize);
        }

        List<EmbeddingData> ordered = response.data().stream()
                .filter(Objects::nonNull)
                .sorted(Comparator.comparingInt(data -> data.index() == null ? Integer.MAX_VALUE : data.index()))
                .toList();

        if (ordered.size() != texts.size()) {
            throw new IllegalStateException("Embedding response contains empty records");
        }

        return ordered.stream()
                .map(this::toVector)
                .collect(Collectors.toList());
    }

    @Override
    public int getDimension() {
        return ragConfig.getEmbedding().getDimension();
    }

    @Override
    public String getModelName() {
        return ragConfig.getEmbedding().getModel();
    }

    private static RestClient createRestClient(String apiKey) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(10));
        requestFactory.setReadTimeout(Duration.ofSeconds(60));

        return RestClient.builder()
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .build();
    }

    private static URI buildEndpoint(String baseUrl, String path) {
        String normalizedBase = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
        String normalizedPath = path == null || path.isBlank() ? "/v1/embeddings"
                : (path.startsWith("/") ? path : "/" + path);
        if (normalizedBase.isBlank()) {
            throw new IllegalArgumentException("Embedding base URL must not be blank");
        }
        return URI.create(normalizedBase + normalizedPath);
    }

    private float[] toVector(EmbeddingData data) {
        if (data.embedding() == null || data.embedding().size() != getDimension()) {
            int actualDimension = data.embedding() == null ? 0 : data.embedding().size();
            throw new IllegalStateException("Embedding vector dimension mismatch: expected "
                    + getDimension() + ", got " + actualDimension);
        }

        float[] vector = new float[data.embedding().size()];
        for (int i = 0; i < data.embedding().size(); i++) {
            vector[i] = data.embedding().get(i).floatValue();
        }
        return vector;
    }

    private record EmbeddingRequest(String model, List<String> input) {}

    private record EmbeddingResponse(List<EmbeddingData> data) {}

    private record EmbeddingData(Integer index, List<Double> embedding) {}
}
