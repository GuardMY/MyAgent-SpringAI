package com.myagent.plugin.rag.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.config.RagConfig;
import com.myagent.plugin.rag.Reranker;
import com.myagent.plugin.rag.VectorStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * HTTP cross-encoder reranker。
 *
 * 调用兼容 SiliconFlow / Jina / Cohere 风格的 rerank API：
 *
 * POST {baseUrl}{path}
 * {
 *   "model": "BAAI/bge-reranker-v2-m3",
 *   "query": "...",
 *   "documents": ["..."]
 * }
 * → { "results": [ { "index": 0, "relevance_score": 0.92 } ] }
 *
 * 只有 {@code myagent.rag.retrieval.rerank.enabled=true} 时创建；
 * 调用失败时由 RagService 回退到 ScoreReranker，保证检索不中断。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "myagent.rag.retrieval.rerank.enabled", havingValue = "true")
public class HttpReranker implements Reranker {

    private final RagConfig.Rerank config;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final URI endpoint;

    public HttpReranker(RagConfig ragConfig, RestClient.Builder restClientBuilder,
                        ObjectMapper objectMapper, HttpClient outboundHttpClient) {
        this.config = ragConfig.getRetrieval().getRerank();
        this.objectMapper = objectMapper;
        String baseUrl = config.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            this.endpoint = null;
            this.restClient = null;
            log.warn("HttpReranker: rerank enabled but base-url is blank, staying disabled");
            return;
        }
        this.endpoint = URI.create(normalizeBaseUrl(baseUrl) + normalizePath(config.getPath()));

        RestClient.Builder builder = restClientBuilder.clone();
        if (config.getApiKey() != null && !config.getApiKey().isBlank()) {
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + config.getApiKey());
        }
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(outboundHttpClient);
        int timeoutMs = config.getTimeoutMs() > 0 ? config.getTimeoutMs() : 10000;
        requestFactory.setReadTimeout(Duration.ofMillis(timeoutMs));
        builder.requestFactory(requestFactory);
        this.restClient = builder.build();
        log.info("HttpReranker: initialized model={}, endpoint={}", config.getModel(), endpoint);
    }

    @Override
    public List<VectorStore.SearchResult> rerank(String query,
                                                 List<VectorStore.SearchResult> candidates,
                                                 int topK) {
        if (!isEnabled()) {
            throw new IllegalStateException("HttpReranker is disabled (base-url missing)");
        }
        if (candidates == null || candidates.isEmpty() || topK <= 0) {
            return List.of();
        }
        List<String> documents = candidates.stream()
                .map(this::documentText)
                .toList();

        RerankRequest request = new RerankRequest(config.getModel(), query, documents);
        JsonNode response = restClient.post()
                .uri(endpoint)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(JsonNode.class);

        JsonNode results = response == null ? null : response.path("results");
        if (results == null || !results.isArray()) {
            throw new IllegalStateException("Rerank response missing results");
        }

        List<VectorStore.SearchResult> reranked = new ArrayList<>();
        for (JsonNode item : results) {
            int index = item.path("index").asInt(-1);
            double score = item.path("relevance_score").asDouble(item.path("score").asDouble(0.0));
            if (index >= 0 && index < candidates.size()) {
                VectorStore.SearchResult original = candidates.get(index);
                reranked.add(new VectorStore.SearchResult(original.id(), score, original.metadata()));
            }
        }
        reranked.sort(Comparator.comparingDouble(VectorStore.SearchResult::score).reversed());
        return reranked.stream().limit(topK).toList();
    }

    @Override
    public String getType() {
        return "http";
    }

    @Override
    public boolean isEnabled() {
        return endpoint != null;
    }

    @Override
    public String getModelName() {
        return config.getModel();
    }

    private String documentText(VectorStore.SearchResult result) {
        String content = result.metadata() == null
                ? "" : result.metadata().getOrDefault("content", "");
        if (content.length() <= config.getMaxDocumentChars()) {
            return content;
        }
        return content.substring(0, config.getMaxDocumentChars());
    }

    private record RerankRequest(String model, String query, List<String> documents) {
    }

    private static String normalizeBaseUrl(String url) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("Rerank base URL must not be blank");
        }
        return url.replaceAll("/+$", "");
    }

    private static String normalizePath(String path) {
        if (path == null || path.isBlank()) {
            return "/v1/rerank";
        }
        return path.startsWith("/") ? path : "/" + path;
    }
}
