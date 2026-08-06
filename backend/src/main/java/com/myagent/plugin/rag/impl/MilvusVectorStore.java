package com.myagent.plugin.rag.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.myagent.config.RagConfig;
import com.myagent.plugin.rag.VectorStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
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
 * Milvus 2.x REST implementation using the v2 VectorDB API.
 *
 * <p>Milvus accepts string primary keys, so document chunk IDs can be stored
 * unchanged. Metadata is stored as dynamic fields, which keeps the schema
 * stable while preserving the custom metadata used by the RAG pipeline.</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "myagent.rag.vector-store", havingValue = "milvus")
public class MilvusVectorStore implements VectorStore {

    private static final String ID_FIELD = "id";
    private static final String VECTOR_FIELD = "vector";
    private static final String METADATA_FIELD = "metadata_json";
    private static final List<String> OUTPUT_FIELDS = List.of(
            ID_FIELD, "content", "kb_id", "doc_id", "chunk_index", METADATA_FIELD);

    private final RagConfig ragConfig;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;
    private final String collectionName;
    private final int dimension;
    private final Object initializationMonitor = new Object();

    private volatile boolean collectionInitialized;

    public MilvusVectorStore(RagConfig ragConfig, RestClient.Builder restClientBuilder,
                             ObjectMapper objectMapper) {
        this.ragConfig = ragConfig;
        this.objectMapper = objectMapper;
        this.collectionName = ragConfig.getMilvus().getCollectionName();
        this.dimension = ragConfig.getEmbedding().getDimension();

        RestClient.Builder builder = restClientBuilder.clone()
                .baseUrl(normalizeBaseUrl(ragConfig.getMilvus().getUrl()));
        String token = ragConfig.getMilvus().getToken();
        if (token != null && !token.isBlank()) {
            String authorization = token.regionMatches(true, 0, "Bearer ", 0, "Bearer ".length())
                    ? token : "Bearer " + token;
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, authorization);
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
                    .limit(limit)
                    .toList();
        } catch (Exception e) {
            log.error("MilvusVectorStore: search failed: {}", e.getMessage(), e);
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
     * Uses dense retrieval plus deterministic lexical blending. The latter is
     * deliberately local so no sparse embedding model is required in Milvus.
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
                    .map(result -> new SearchResult(result.id(),
                            0.75 * result.score() + 0.25 * keywordScore(result.metadata(), keyword),
                            result.metadata()))
                    .filter(result -> result.score() >= threshold)
                    .sorted(Comparator.comparingDouble(SearchResult::score).reversed())
                    .limit(limit)
                    .toList();
        } catch (Exception e) {
            log.error("MilvusVectorStore: hybrid search failed: {}", e.getMessage(), e);
            return List.of();
        }
    }

    @Override
    public void delete(String id) {
        ensureCollection();
        ObjectNode request = objectMapper.createObjectNode();
        request.put("collectionName", collectionName);
        request.put("filter", ID_FIELD + " in [" + stringLiteral(id) + "]");
        post("/v2/vectordb/entities/delete", request);
    }

    @Override
    public void clear() {
        ensureCollection();
        ObjectNode request = objectMapper.createObjectNode();
        request.put("collectionName", collectionName);
        request.put("filter", ID_FIELD + " != " + stringLiteral(""));
        post("/v2/vectordb/entities/delete", request);
    }

    @Override
    public long count() {
        ensureCollection();
        ObjectNode request = objectMapper.createObjectNode();
        request.put("collectionName", collectionName);
        request.put("filter", ID_FIELD + " != " + stringLiteral(""));
        request.putArray("outputFields").add("count(*)");
        JsonNode response = post("/v2/vectordb/entities/query", request);
        JsonNode data = response.path("data");
        if (!data.isArray() || data.isEmpty()) {
            return 0L;
        }
        JsonNode value = data.get(0);
        return value.path("count(*)").asLong(value.path("count").asLong(0L));
    }

    @Override
    public String getStoreName() {
        return "Milvus";
    }

    private void upsert(List<VectorRecord> records) {
        ensureCollection();
        ObjectNode request = objectMapper.createObjectNode();
        request.put("collectionName", collectionName);
        ArrayNode data = request.putArray("data");
        for (VectorRecord record : records) {
            ObjectNode entity = data.addObject();
            entity.put(ID_FIELD, record.id());
            ArrayNode vector = entity.putArray(VECTOR_FIELD);
            for (float value : record.vector()) {
                vector.add(value);
            }

            Map<String, String> metadata = VectorStoreSupport.copyMetadata(record.metadata());
            metadata.forEach(entity::put);
            entity.put(METADATA_FIELD, writeMetadata(metadata));
        }
        post("/v2/vectordb/entities/upsert", request);
        log.debug("MilvusVectorStore: upserted {} records into {}", records.size(), collectionName);
    }

    private List<SearchResult> searchCandidates(float[] queryVector, int limit,
                                                  Map<String, String> filter) {
        ensureCollection();
        ObjectNode request = objectMapper.createObjectNode();
        request.put("collectionName", collectionName);
        ArrayNode data = request.putArray("data");
        ArrayNode vector = data.addArray();
        for (float value : queryVector) {
            vector.add(value);
        }
        request.put("annsField", VECTOR_FIELD);
        request.put("limit", limit);
        ArrayNode outputFields = request.putArray("outputFields");
        OUTPUT_FIELDS.forEach(outputFields::add);

        String expression = buildFilter(filter);
        if (!expression.isBlank()) {
            request.put("filter", expression);
        }

        return toSearchResults(post("/v2/vectordb/entities/search", request), filter);
    }

    private List<SearchResult> toSearchResults(JsonNode response, Map<String, String> filter) {
        JsonNode data = response.path("data");
        if (data.isArray() && !data.isEmpty() && data.get(0).isArray()) {
            data = data.get(0);
        }
        if (!data.isArray()) {
            return List.of();
        }

        List<SearchResult> results = new ArrayList<>();
        for (JsonNode hit : data) {
            JsonNode entity = hit.path("entity").isObject() ? hit.path("entity") : hit;
            Map<String, String> metadata = readMetadata(entity.path(METADATA_FIELD).asText(""));
            copyKnownMetadata(metadata, entity);
            copyKnownMetadata(metadata, hit);
            if (!matchesFilter(metadata, filter)) {
                continue;
            }

            String id = entity.path(ID_FIELD).asText(hit.path(ID_FIELD).asText());
            if (id.isBlank()) {
                continue;
            }
            // COSINE search returns similarity (larger is closer) in Milvus.
            double score = VectorStoreSupport.clamp(hit.path("distance").asDouble(
                    hit.path("score").asDouble(0.0)));
            results.add(new SearchResult(id, score, metadata));
        }
        return results;
    }

    private void copyKnownMetadata(Map<String, String> metadata, JsonNode entity) {
        for (String field : OUTPUT_FIELDS) {
            if (!ID_FIELD.equals(field) && !METADATA_FIELD.equals(field) && entity.has(field)) {
                metadata.putIfAbsent(field, entity.path(field).asText(""));
            }
        }
    }

    private String buildFilter(Map<String, String> filter) {
        if (filter == null || filter.isEmpty()) {
            return "";
        }
        List<String> expressions = new ArrayList<>();
        for (Map.Entry<String, String> entry : filter.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()
                    || entry.getValue() == null || entry.getValue().isBlank()) {
                continue;
            }
            if (!entry.getKey().matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throw new IllegalArgumentException("Unsupported Milvus filter field: " + entry.getKey());
            }
            expressions.add(entry.getKey() + " == " + stringLiteral(entry.getValue()));
        }
        return String.join(" && ", expressions);
    }

    private boolean matchesFilter(Map<String, String> metadata, Map<String, String> filter) {
        if (filter == null || filter.isEmpty()) {
            return true;
        }
        for (Map.Entry<String, String> entry : filter.entrySet()) {
            if (entry.getKey() != null && !entry.getKey().isBlank()
                    && entry.getValue() != null && !entry.getValue().isBlank()
                    && !entry.getValue().equals(metadata.get(entry.getKey()))) {
                return false;
            }
        }
        return true;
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
            log.info("MilvusVectorStore: collection '{}' is ready (dimension={})", collectionName, dimension);
        }
    }

    private boolean collectionExists() {
        ObjectNode request = objectMapper.createObjectNode();
        request.put("collectionName", collectionName);
        try {
            JsonNode response = post("/v2/vectordb/collections/has", request);
            JsonNode data = response.path("data");
            return data.path("has").asBoolean(data.asBoolean(false));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return false;
            }
            throw e;
        }
    }

    private void createCollection() {
        ObjectNode request = objectMapper.createObjectNode();
        request.put("collectionName", collectionName);
        request.put("dimension", dimension);
        request.put("metricType", "COSINE");
        request.put("primaryFieldName", ID_FIELD);
        request.put("idType", "VarChar");
        request.put("vectorFieldName", VECTOR_FIELD);
        request.put("enableDynamicField", true);
        request.putObject("params").put("max_length", 512);
        try {
            post("/v2/vectordb/collections/create", request);
        } catch (RestClientResponseException e) {
            // A concurrent instance may have created the collection first.
            if (e.getStatusCode().value() != 409 || !collectionExists()) {
                throw e;
            }
        }
    }

    private JsonNode post(String path, ObjectNode request) {
        JsonNode response = restClient.post()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(JsonNode.class);
        if (response == null) {
            throw new IllegalStateException("Milvus returned an empty response for " + path);
        }
        int code = response.path("code").asInt(0);
        if (code != 0) {
            throw new IllegalStateException("Milvus request failed for " + path + ": "
                    + response.path("message").asText(response.toString()));
        }
        return response;
    }

    private Map<String, String> readMetadata(String value) {
        Map<String, String> metadata = new LinkedHashMap<>();
        if (value == null || value.isBlank()) {
            return metadata;
        }
        try {
            JsonNode node = objectMapper.readTree(value);
            if (node.isObject()) {
                node.fields().forEachRemaining(entry -> metadata.put(entry.getKey(),
                        entry.getValue().isValueNode() ? entry.getValue().asText("")
                                : entry.getValue().toString()));
            }
        } catch (JsonProcessingException e) {
            log.warn("MilvusVectorStore: ignored unreadable metadata JSON: {}", e.getMessage());
        }
        return metadata;
    }

    private String writeMetadata(Map<String, String> metadata) {
        try {
            return objectMapper.writeValueAsString(metadata);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Could not serialize vector metadata", e);
        }
    }

    private String stringLiteral(String value) {
        try {
            return objectMapper.writeValueAsString(value == null ? "" : value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Could not encode Milvus filter value", e);
        }
    }

    private static String normalizeBaseUrl(String url) {
        if (url == null || url.isBlank()) {
            return "http://milvus:19530";
        }
        return url.replaceAll("/+$", "");
    }
}
