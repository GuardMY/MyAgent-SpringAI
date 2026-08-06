package com.myagent.plugin.rag.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.myagent.config.RagConfig;
import com.myagent.plugin.rag.VectorStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Qdrant REST implementation backed by a single cosine-distance collection.
 *
 * <p>The collection is initialized only when an operation first needs it. This
 * keeps application startup independent from Qdrant container startup order.</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "myagent.rag.vector-store", havingValue = "qdrant")
public class QdrantVectorStore implements VectorStore {

    private static final String RECORD_ID_FIELD = "vector_id";

    private final RagConfig ragConfig;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;
    private final String collectionName;
    private final int dimension;
    private final Object initializationMonitor = new Object();

    private volatile boolean collectionInitialized;

    public QdrantVectorStore(RagConfig ragConfig, RestClient.Builder restClientBuilder,
                             ObjectMapper objectMapper) {
        this.ragConfig = ragConfig;
        this.objectMapper = objectMapper;
        this.collectionName = ragConfig.getQdrant().getCollectionName();
        this.dimension = ragConfig.getEmbedding().getDimension();

        RestClient.Builder builder = restClientBuilder.clone()
                .baseUrl(normalizeBaseUrl(ragConfig.getQdrant().getUrl()));
        String apiKey = ragConfig.getQdrant().getApiKey();
        if (apiKey != null && !apiKey.isBlank()) {
            builder.defaultHeader("api-key", apiKey);
        }
        this.restClient = builder.build();
    }

    @Override
    public void insert(String id, float[] vector, Map<String, String> metadata) {
        VectorStoreSupport.validateVector(vector, dimension, "insert");
        upsert(List.of(new VectorRecord(id, vector, metadata)));
    }

    @Override
    public void batchInsert(List<VectorRecord> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        for (VectorRecord record : records) {
            if (record == null) {
                throw new IllegalArgumentException("Vector batch contains a null record");
            }
            VectorStoreSupport.validateVector(record.vector(), dimension, "batch insert");
        }
        upsert(records);
    }

    @Override
    public List<SearchResult> search(float[] queryVector, int topK, Map<String, String> filter) {
        return search(queryVector, topK, filter, null);
    }

    /**
     * Supports the optional per-request threshold added by the RAG API.
     */
    @Override
    public List<SearchResult> search(float[] queryVector, int topK, Map<String, String> filter,
                                     Double similarityThreshold) {
        VectorStoreSupport.validateVector(queryVector, dimension, "search");
        int limit = VectorStoreSupport.normalizeTopK(topK, ragConfig.getRetrieval().getMaxTopK());
        double threshold = VectorStoreSupport.effectiveThreshold(
                similarityThreshold, ragConfig.getRetrieval().getSimilarityThreshold());

        try {
            return searchCandidates(queryVector, limit, filter).stream()
                    .filter(result -> result.score() >= threshold)
                    .toList();
        } catch (Exception e) {
            log.error("QdrantVectorStore: search failed: {}", e.getMessage(), e);
            return List.of();
        }
    }

    @Override
    public List<SearchResult> hybridSearch(float[] queryVector, String keyword, int topK) {
        return hybridSearch(queryVector, keyword, topK, null, null);
    }

    @Override
    public List<SearchResult> hybridSearch(float[] queryVector, String keyword, int topK,
                                           Map<String, String> filter) {
        return hybridSearch(queryVector, keyword, topK, filter, null);
    }

    /**
     * Qdrant's dense collection is combined with a deterministic lexical score
     * from the stored content. This avoids requiring a sparse embedding model
     * while still giving keyword matches a visible ranking boost.
     */
    @Override
    public List<SearchResult> hybridSearch(float[] queryVector, String keyword, int topK,
                                           Map<String, String> filter,
                                           Double similarityThreshold) {
        if (keyword == null || keyword.isBlank()) {
            return search(queryVector, topK, filter, similarityThreshold);
        }

        VectorStoreSupport.validateVector(queryVector, dimension, "hybrid search");
        int limit = VectorStoreSupport.normalizeTopK(topK, ragConfig.getRetrieval().getMaxTopK());
        int candidateLimit = Math.min(100, Math.max(limit, limit * 5));
        double threshold = VectorStoreSupport.effectiveThreshold(
                similarityThreshold, ragConfig.getRetrieval().getSimilarityThreshold());

        try {
            return searchCandidates(queryVector, candidateLimit, filter).stream()
                    .map(result -> new SearchResult(
                            result.id(),
                            0.75 * result.score() + 0.25 * keywordScore(result.metadata(), keyword),
                            result.metadata()))
                    .filter(result -> result.score() >= threshold)
                    .sorted(Comparator.comparingDouble(SearchResult::score).reversed())
                    .limit(limit)
                    .toList();
        } catch (Exception e) {
            log.error("QdrantVectorStore: hybrid search failed: {}", e.getMessage(), e);
            return List.of();
        }
    }

    @Override
    public void delete(String id) {
        ensureCollection();
        ObjectNode request = objectMapper.createObjectNode();
        request.putArray("points").add(VectorStoreSupport.toStableUuid(id).toString());
        restClient.post()
                .uri("/collections/{collectionName}/points/delete?wait=true", collectionName)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public void clear() {
        ensureCollection();
        ObjectNode request = objectMapper.createObjectNode();
        request.putObject("filter");
        restClient.post()
                .uri("/collections/{collectionName}/points/delete?wait=true", collectionName)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public long count() {
        ensureCollection();
        ObjectNode request = objectMapper.createObjectNode();
        request.put("exact", true);
        JsonNode response = restClient.post()
                .uri("/collections/{collectionName}/points/count", collectionName)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(JsonNode.class);
        return response == null ? 0L : response.path("result").path("count").asLong(0L);
    }

    @Override
    public String getStoreName() {
        return "Qdrant";
    }

    private void upsert(List<VectorRecord> records) {
        ensureCollection();
        ObjectNode request = objectMapper.createObjectNode();
        ArrayNode points = request.putArray("points");
        for (VectorRecord record : records) {
            ObjectNode point = points.addObject();
            point.put("id", VectorStoreSupport.toStableUuid(record.id()).toString());
            ArrayNode vector = point.putArray("vector");
            for (float value : record.vector()) {
                vector.add(value);
            }

            ObjectNode payload = point.putObject("payload");
            Map<String, String> metadata = VectorStoreSupport.copyMetadata(record.metadata());
            metadata.put(RECORD_ID_FIELD, record.id());
            metadata.forEach(payload::put);
        }

        restClient.put()
                .uri("/collections/{collectionName}/points?wait=true", collectionName)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .toBodilessEntity();
        log.debug("QdrantVectorStore: upserted {} records into {}", records.size(), collectionName);
    }

    private List<SearchResult> searchCandidates(float[] queryVector, int limit,
                                                  Map<String, String> filter) {
        ensureCollection();
        ObjectNode request = objectMapper.createObjectNode();
        ArrayNode vector = request.putArray("vector");
        for (float value : queryVector) {
            vector.add(value);
        }
        request.put("limit", limit);
        request.put("with_payload", true);
        request.put("with_vector", false);

        ObjectNode qdrantFilter = buildFilter(filter);
        if (qdrantFilter != null) {
            request.set("filter", qdrantFilter);
        }

        JsonNode response = restClient.post()
                .uri("/collections/{collectionName}/points/search", collectionName)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(JsonNode.class);
        return toSearchResults(response);
    }

    private ObjectNode buildFilter(Map<String, String> filter) {
        if (filter == null || filter.isEmpty()) {
            return null;
        }
        ObjectNode qdrantFilter = objectMapper.createObjectNode();
        ArrayNode must = qdrantFilter.putArray("must");
        for (Map.Entry<String, String> entry : filter.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()
                    || entry.getValue() == null || entry.getValue().isBlank()) {
                continue;
            }
            ObjectNode condition = must.addObject();
            condition.put("key", entry.getKey());
            condition.putObject("match").put("value", entry.getValue());
        }
        return must.isEmpty() ? null : qdrantFilter;
    }

    private List<SearchResult> toSearchResults(JsonNode response) {
        JsonNode matches = response == null ? null : response.path("result");
        if (matches == null || !matches.isArray()) {
            return List.of();
        }

        List<SearchResult> results = new ArrayList<>();
        for (JsonNode match : matches) {
            JsonNode payload = match.path("payload");
            Map<String, String> metadata = payloadToMetadata(payload);
            String id = metadata.remove(RECORD_ID_FIELD);
            if (id == null || id.isBlank()) {
                id = match.path("id").asText();
            }
            double score = VectorStoreSupport.normalizeCosineSimilarity(match.path("score").asDouble(-1.0));
            results.add(new SearchResult(id, score, metadata));
        }
        return results;
    }

    private Map<String, String> payloadToMetadata(JsonNode payload) {
        Map<String, String> metadata = new LinkedHashMap<>();
        if (payload == null || !payload.isObject()) {
            return metadata;
        }
        payload.fields().forEachRemaining(entry -> {
            JsonNode value = entry.getValue();
            if (value.isValueNode()) {
                metadata.put(entry.getKey(), value.asText(""));
            } else {
                metadata.put(entry.getKey(), value.toString());
            }
        });
        return metadata;
    }

    private void ensureCollection() {
        if (collectionInitialized) {
            return;
        }
        synchronized (initializationMonitor) {
            if (collectionInitialized) {
                return;
            }
            if (!collectionExists()) {
                createCollection();
            }
            collectionInitialized = true;
            log.info("QdrantVectorStore: collection '{}' is ready (dimension={})", collectionName, dimension);
        }
    }

    private boolean collectionExists() {
        try {
            restClient.get()
                    .uri("/collections/{collectionName}", collectionName)
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return false;
            }
            throw e;
        }
    }

    private void createCollection() {
        ObjectNode request = objectMapper.createObjectNode();
        ObjectNode vectors = request.putObject("vectors");
        vectors.put("size", dimension);
        vectors.put("distance", "Cosine");
        try {
            restClient.put()
                    .uri("/collections/{collectionName}", collectionName)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientResponseException e) {
            // A second application instance may have won the collection creation race.
            if (e.getStatusCode().value() != 409 || !collectionExists()) {
                throw e;
            }
        }
    }

    private double keywordScore(Map<String, String> metadata, String keyword) {
        String content = metadata.getOrDefault("content", "").toLowerCase(Locale.ROOT);
        String phrase = keyword.trim().toLowerCase(Locale.ROOT);
        if (content.isBlank() || phrase.isBlank()) {
            return 0.0;
        }
        if (content.contains(phrase)) {
            return 1.0;
        }

        String[] words = phrase.split("\\s+");
        int matched = 0;
        int total = 0;
        for (String word : words) {
            if (!word.isBlank()) {
                total++;
                if (content.contains(word)) {
                    matched++;
                }
            }
        }
        return total == 0 ? 0.0 : (double) matched / total;
    }

    private static String normalizeBaseUrl(String url) {
        if (url == null || url.isBlank()) {
            return "http://qdrant:6333";
        }
        return url.replaceAll("/+$", "");
    }
}
