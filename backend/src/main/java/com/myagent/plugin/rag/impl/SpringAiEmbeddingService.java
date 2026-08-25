package com.myagent.plugin.rag.impl;

import com.myagent.config.RagConfig;
import com.myagent.config.CacheConfig;
import com.myagent.plugin.rag.EmbeddingService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
    private volatile CacheManager cacheManager;

    @Autowired
    public SpringAiEmbeddingService(
            RagConfig ragConfig,
            @Value("${spring.ai.openai.embedding.api-key:${LLM_API_KEY:}}") String apiKey,
            @Value("${spring.ai.openai.embedding.base-url:https://api.openai.com}") String baseUrl,
            @Value("${spring.ai.openai.embedding.embeddings-path:/v1/embeddings}") String embeddingsPath,
            HttpClient outboundHttpClient) {
        this(ragConfig, createRestClient(apiKey, outboundHttpClient), buildEndpoint(baseUrl, embeddingsPath));
    }

    SpringAiEmbeddingService(RagConfig ragConfig, RestClient restClient, URI embeddingEndpoint) {
        this.ragConfig = ragConfig;
        this.embeddingEndpoint = embeddingEndpoint;
        this.restClient = restClient;

        log.info("SpringAiEmbeddingService: initialized with model={}, dimension={}, endpoint={}",
                getModelName(), getDimension(), embeddingEndpoint);
    }

    /** Optional so direct unit tests and local deployments without Redis keep working. */
    @Autowired(required = false)
    public void setCacheManager(CacheManager cacheManager) {
        this.cacheManager = cacheManager;
    }

    @Override
    public float[] embed(String text) {
        if (text == null || text.isBlank()) {
            return new float[getDimension()];
        }
        String normalized = normalizeText(text);
        String key = cacheKey(normalized);
        float[] cached = readVector(CacheConfig.EMBEDDING_QUERY, key);
        if (cached != null) {
            return cached;
        }

        try {
            float[] vector = embedRequest(List.of(text)).get(0);
            writeVector(CacheConfig.EMBEDDING_QUERY, key, vector);
            return vector.clone();
        } catch (Exception e) {
            log.error("Embedding request failed for one input: {}", e.getMessage());
            throw new RuntimeException("Embedding failed: " + e.getMessage(), e);
        }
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
            List<float[]> vectors = new ArrayList<>(Collections.nCopies(texts.size(), null));
            List<String> missInputs = new ArrayList<>();
            List<String> missKeys = new ArrayList<>();
            List<Integer> missIndexes = new ArrayList<>();

            for (int index = 0; index < texts.size(); index++) {
                String normalized = normalizeText(texts.get(index));
                String key = cacheKey(normalized);
                float[] cached = normalized.isBlank()
                        ? new float[getDimension()]
                        : readVector(CacheConfig.EMBEDDING_CHUNK, key);
                if (cached != null) {
                    vectors.set(index, cached);
                } else {
                    missInputs.add(texts.get(index));
                    missKeys.add(key);
                    missIndexes.add(index);
                }
            }

            for (int start = 0; start < missInputs.size(); start += batchSize) {
                int end = Math.min(start + batchSize, missInputs.size());
                List<float[]> fetched = embedRequest(missInputs.subList(start, end));
                for (int offset = 0; offset < fetched.size(); offset++) {
                    int originalIndex = missIndexes.get(start + offset);
                    float[] vector = fetched.get(offset);
                    vectors.set(originalIndex, vector.clone());
                    writeVector(CacheConfig.EMBEDDING_CHUNK,
                            missKeys.get(start + offset), vector);
                }
            }
            return vectors.stream().map(vector -> vector == null
                    ? new float[getDimension()] : vector.clone()).collect(Collectors.toList());
        } catch (Exception e) {
            log.error("Embedding request failed for {} input(s): {}", texts.size(), e.getMessage());
            throw new RuntimeException("Embedding failed: " + e.getMessage(), e);
        }
    }

    private String normalizeText(String text) {
        return text == null ? "" : text.trim();
    }

    /** Cache keys contain only model identity and a digest, never document/query text. */
    private String cacheKey(String normalizedText) {
        return "embedding:v1:" + safe(ragConfig.getEmbedding().getProvider())
                + ":" + sha256(embeddingEndpoint.toString())
                + ":" + safe(getModelName())
                + ":" + getDimension()
                + ":" + sha256(normalizedText);
    }

    private float[] readVector(String cacheName, String key) {
        Cache cache = cache(cacheName);
        if (cache == null) {
            return null;
        }
        try {
            return asVector(cache.get(key));
        } catch (RuntimeException e) {
            // Redis is an optimization; an outage must not block embedding.
            log.trace("Embedding cache read failed: {}", e.getMessage());
            return null;
        }
    }

    private void writeVector(String cacheName, String key, float[] vector) {
        Cache cache = cache(cacheName);
        if (cache == null || vector == null) {
            return;
        }
        try {
            cache.put(key, vector.clone());
        } catch (RuntimeException e) {
            log.trace("Embedding cache write failed: {}", e.getMessage());
        }
    }

    private Cache cache(String name) {
        if (cacheManager == null) {
            return null;
        }
        try {
            return cacheManager.getCache(name);
        } catch (RuntimeException e) {
            log.trace("Embedding cache unavailable: {}", e.getMessage());
            return null;
        }
    }

    private float[] asVector(Cache.ValueWrapper wrapper) {
        if (wrapper == null || wrapper.get() == null) {
            return null;
        }
        Object value = wrapper.get();
        if (value instanceof float[] vector) {
            return vector.length == getDimension() ? vector.clone() : null;
        }
        if (value instanceof double[] vector && vector.length == getDimension()) {
            float[] result = new float[vector.length];
            for (int i = 0; i < vector.length; i++) result[i] = (float) vector[i];
            return result;
        }
        if (value instanceof List<?> values && values.size() == getDimension()) {
            float[] result = new float[values.size()];
            for (int i = 0; i < values.size(); i++) {
                if (!(values.get(i) instanceof Number number)) return null;
                result[i] = number.floatValue();
            }
            return result;
        }
        return null;
    }

    private static String safe(String value) {
        if (value == null || value.isBlank()) return "unknown";
        return value.trim().replaceAll("[^A-Za-z0-9._~-]", "_");
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte b : digest) result.append(String.format(Locale.ROOT, "%02x", b));
            return result.toString();
        } catch (Exception e) {
            return Integer.toHexString(value.hashCode());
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

    private static RestClient createRestClient(String apiKey, HttpClient outboundHttpClient) {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(outboundHttpClient);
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
