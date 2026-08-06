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
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Weaviate 1.x REST/GraphQL implementation using caller-provided embeddings.
 *
 * <p>Only a small, stable set of Weaviate properties is modeled in the
 * schema. The complete metadata map is retained as JSON, while {@code kbId}
 * remains a filterable property for knowledge-base scoped retrieval.</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "myagent.rag.vector-store", havingValue = "weaviate")
public class WeaviateVectorStore implements VectorStore {

    private static final int DELETE_BATCH_LIMIT = 10_000;
    private static final String VECTOR_ID_PROPERTY = "vectorId";
    private static final String CONTENT_PROPERTY = "content";
    private static final String KB_ID_PROPERTY = "kbId";
    private static final String METADATA_PROPERTY = "metadataJson";

    private final RagConfig ragConfig;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;
    private final String objectClass;
    private final int dimension;
    private final Object initializationMonitor = new Object();

    private volatile boolean schemaInitialized;

    public WeaviateVectorStore(RagConfig ragConfig, RestClient.Builder restClientBuilder,
                               ObjectMapper objectMapper) {
        this.ragConfig = ragConfig;
        this.objectMapper = objectMapper;
        this.objectClass = ragConfig.getWeaviate().getCollectionName();
        this.dimension = ragConfig.getEmbedding().getDimension();

        RestClient.Builder builder = restClientBuilder.clone()
                .baseUrl(normalizeBaseUrl(ragConfig.getWeaviate().getUrl()));
        String apiKey = ragConfig.getWeaviate().getApiKey();
        if (apiKey != null && !apiKey.isBlank()) {
            String authorization = apiKey.regionMatches(true, 0, "Bearer ", 0, "Bearer ".length())
                    ? apiKey : "Bearer " + apiKey;
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, authorization);
        }
        this.restClient = builder.build();
    }

    @Override
    public void insert(String id, float[] vector, Map<String, String> metadata) {
        VectorStoreSupport.validateVector(vector, dimension, "insert");
        ensureSchema();
        upsertObject(new VectorRecord(id, vector, metadata));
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

        ensureSchema();
        ObjectNode request = objectMapper.createObjectNode();
        ArrayNode objects = request.putArray("objects");
        for (VectorRecord record : records) {
            objects.add(buildObject(record));
        }

        JsonNode response = restClient.post()
                .uri("/v1/batch/objects")
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(JsonNode.class);
        replaceFailedBatchObjects(response, records);
        log.debug("WeaviateVectorStore: batch submitted {} records to {}", records.size(), objectClass);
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
            return searchCandidates(queryVector, limit, filter, null).stream()
                    .filter(result -> matchesFilter(result.metadata(), filter))
                    .filter(result -> result.score() >= threshold)
                    .limit(limit)
                    .toList();
        } catch (Exception e) {
            log.error("WeaviateVectorStore: search failed: {}", e.getMessage(), e);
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
     * Uses Weaviate's native hybrid operator with the supplied dense vector and
     * a 75/25 vector-to-keyword blend.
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
        double threshold = VectorStoreSupport.effectiveThreshold(
                similarityThreshold, ragConfig.getRetrieval().getSimilarityThreshold());

        try {
            return searchCandidates(queryVector, limit, filter, keyword).stream()
                    .filter(result -> matchesFilter(result.metadata(), filter))
                    .filter(result -> result.score() >= threshold)
                    .limit(limit)
                    .toList();
        } catch (Exception e) {
            log.error("WeaviateVectorStore: hybrid search failed: {}", e.getMessage(), e);
            return List.of();
        }
    }

    @Override
    public void delete(String id) {
        ensureSchema();
        try {
            restClient.delete()
                    .uri("/v1/objects/{id}?class={objectClass}",
                            VectorStoreSupport.toStableUuid(id).toString(), objectClass)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() != 404) {
                throw e;
            }
        }
    }

    @Override
    public void clear() {
        ensureSchema();
        while (true) {
            ObjectNode request = objectMapper.createObjectNode();
            ObjectNode match = request.putObject("match");
            match.put("class", objectClass);
            // Weaviate's batch-delete endpoint requires an explicit where clause.
            ObjectNode where = match.putObject("where");
            where.putArray("path").add("id");
            where.put("operator", "Like");
            where.put("valueText", "*");
            request.put("output", "minimal");
            request.put("limit", DELETE_BATCH_LIMIT);

            JsonNode response = restClient.method(HttpMethod.DELETE)
                    .uri("/v1/batch/objects")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(JsonNode.class);
            long failed = response == null ? 0L : response.path("results").path("failed").asLong(0L);
            long successful = response == null ? 0L
                    : response.path("results").path("successful").asLong(0L);
            if (failed > 0L) {
                throw new IllegalStateException("Weaviate failed to delete " + failed + " vector records");
            }
            if (successful < DELETE_BATCH_LIMIT) {
                return;
            }
        }
    }

    @Override
    public long count() {
        ensureSchema();
        String query = "{ Aggregate { " + objectClass + " { meta { count } } } }";
        JsonNode response = executeGraphql(query);
        return response.path("data").path("Aggregate").path(objectClass)
                .path(0).path("meta").path("count").asLong(0L);
    }

    @Override
    public String getStoreName() {
        return "Weaviate";
    }

    private void upsertObject(VectorRecord record) {
        ObjectNode object = buildObject(record);
        try {
            restClient.post()
                    .uri("/v1/objects")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(object)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() != 409 && e.getStatusCode().value() != 422) {
                throw e;
            }
            replaceObject(record);
        }
    }

    private void replaceObject(VectorRecord record) {
        restClient.put()
                .uri("/v1/objects/{id}", VectorStoreSupport.toStableUuid(record.id()).toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(buildObject(record))
                .retrieve()
                .toBodilessEntity();
    }

    private ObjectNode buildObject(VectorRecord record) {
        ObjectNode object = objectMapper.createObjectNode();
        object.put("class", objectClass);
        object.put("id", VectorStoreSupport.toStableUuid(record.id()).toString());

        Map<String, String> metadata = VectorStoreSupport.copyMetadata(record.metadata());
        ObjectNode properties = object.putObject("properties");
        properties.put(VECTOR_ID_PROPERTY, record.id());
        properties.put(CONTENT_PROPERTY, metadata.getOrDefault("content", ""));
        properties.put(KB_ID_PROPERTY, metadata.getOrDefault("kb_id", ""));
        properties.put(METADATA_PROPERTY, writeMetadata(metadata));

        ArrayNode vector = object.putArray("vector");
        for (float value : record.vector()) {
            vector.add(value);
        }
        return object;
    }

    private void replaceFailedBatchObjects(JsonNode response, List<VectorRecord> records) {
        if (response == null) {
            return;
        }
        JsonNode objectResults = response.isArray() ? response : response.path("objects");
        if (!objectResults.isArray()) {
            return;
        }

        Map<String, VectorRecord> recordsByUuid = new LinkedHashMap<>();
        for (VectorRecord record : records) {
            recordsByUuid.put(VectorStoreSupport.toStableUuid(record.id()).toString(), record);
        }

        for (int index = 0; index < objectResults.size(); index++) {
            JsonNode result = objectResults.get(index);
            String status = result.path("result").path("status").asText();
            if ("SUCCESS".equalsIgnoreCase(status)) {
                continue;
            }
            String id = result.path("id").asText();
            VectorRecord record = recordsByUuid.get(id);
            if (record == null && index < records.size()) {
                record = records.get(index);
            }
            if (record == null) {
                throw new IllegalStateException("Weaviate batch response did not identify a failed object");
            }
            replaceObject(record);
        }
    }

    private List<SearchResult> searchCandidates(float[] queryVector, int limit,
                                                  Map<String, String> filter, String keyword) {
        ensureSchema();
        String arguments;
        String additionalFields;
        if (keyword == null) {
            arguments = "nearVector: {vector: " + vectorLiteral(queryVector) + "}, limit: " + limit;
            additionalFields = "id distance";
        } else {
            arguments = "hybrid: {query: " + graphQlString(keyword)
                    + ", vector: " + vectorLiteral(queryVector) + ", alpha: 0.75}, limit: " + limit;
            additionalFields = "id score";
        }

        String where = whereClause(filter);
        if (!where.isBlank()) {
            arguments += ", where: " + where;
        }
        String query = "{ Get { " + objectClass + "(" + arguments + ") { "
                + VECTOR_ID_PROPERTY + " " + CONTENT_PROPERTY + " " + KB_ID_PROPERTY + " "
                + METADATA_PROPERTY + " _additional { " + additionalFields + " } } } }";
        JsonNode response = executeGraphql(query);
        JsonNode objects = response.path("data").path("Get").path(objectClass);
        if (!objects.isArray()) {
            return List.of();
        }

        List<SearchResult> results = new ArrayList<>();
        for (JsonNode object : objects) {
            Map<String, String> metadata = readMetadata(object.path(METADATA_PROPERTY).asText(""));
            metadata.putIfAbsent("content", object.path(CONTENT_PROPERTY).asText(""));
            metadata.putIfAbsent("kb_id", object.path(KB_ID_PROPERTY).asText(""));

            JsonNode additional = object.path("_additional");
            double score = keyword == null
                    ? VectorStoreSupport.normalizeCosineDistance(additional.path("distance").asDouble(2.0))
                    : VectorStoreSupport.clamp(additional.path("score").asDouble(0.0));
            String id = object.path(VECTOR_ID_PROPERTY).asText(additional.path("id").asText());
            results.add(new SearchResult(id, score, metadata));
        }
        return results;
    }

    private JsonNode executeGraphql(String query) {
        ObjectNode request = objectMapper.createObjectNode();
        request.put("query", query);
        JsonNode response = restClient.post()
                .uri("/v1/graphql")
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(JsonNode.class);
        if (response == null) {
            throw new IllegalStateException("Weaviate returned an empty GraphQL response");
        }
        JsonNode errors = response.path("errors");
        if (errors.isArray() && !errors.isEmpty()) {
            throw new IllegalStateException("Weaviate GraphQL error: " + errors);
        }
        return response;
    }

    private String whereClause(Map<String, String> filter) {
        if (filter == null) {
            return "";
        }
        String kbId = filter.get("kb_id");
        if (kbId == null || kbId.isBlank()) {
            return "";
        }
        return "{path: [\"" + KB_ID_PROPERTY + "\"], operator: Equal, valueText: "
                + graphQlString(kbId) + "}";
    }

    private boolean matchesFilter(Map<String, String> metadata, Map<String, String> filter) {
        if (filter == null || filter.isEmpty()) {
            return true;
        }
        for (Map.Entry<String, String> entry : filter.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()
                    || entry.getValue() == null || entry.getValue().isBlank()) {
                continue;
            }
            if (!entry.getValue().equals(metadata.get(entry.getKey()))) {
                return false;
            }
        }
        return true;
    }

    private Map<String, String> readMetadata(String value) {
        Map<String, String> metadata = new LinkedHashMap<>();
        if (value == null || value.isBlank()) {
            return metadata;
        }
        try {
            JsonNode node = objectMapper.readTree(value);
            if (!node.isObject()) {
                return metadata;
            }
            node.fields().forEachRemaining(entry -> {
                JsonNode metadataValue = entry.getValue();
                metadata.put(entry.getKey(), metadataValue.isValueNode()
                        ? metadataValue.asText("") : metadataValue.toString());
            });
        } catch (JsonProcessingException e) {
            log.warn("WeaviateVectorStore: ignored unreadable metadata JSON: {}", e.getMessage());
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

    private void ensureSchema() {
        if (schemaInitialized) {
            return;
        }
        synchronized (initializationMonitor) {
            if (schemaInitialized) {
                return;
            }
            if (!schemaExists()) {
                createSchema();
            }
            schemaInitialized = true;
            log.info("WeaviateVectorStore: class '{}' is ready (dimension={})", objectClass, dimension);
        }
    }

    private boolean schemaExists() {
        try {
            restClient.get()
                    .uri("/v1/schema/{objectClass}", objectClass)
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

    private void createSchema() {
        ObjectNode schema = objectMapper.createObjectNode();
        schema.put("class", objectClass);
        schema.put("vectorizer", "none");
        schema.putObject("vectorIndexConfig").put("distance", "cosine");

        ArrayNode properties = schema.putArray("properties");
        addTextProperty(properties, VECTOR_ID_PROPERTY, true, false);
        addTextProperty(properties, CONTENT_PROPERTY, false, true);
        addTextProperty(properties, KB_ID_PROPERTY, true, false);
        addTextProperty(properties, METADATA_PROPERTY, false, false);

        try {
            restClient.post()
                    .uri("/v1/schema")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(schema)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientResponseException e) {
            // Another application instance may have created the class first.
            int status = e.getStatusCode().value();
            if ((status != 409 && status != 422) || !schemaExists()) {
                throw e;
            }
        }
    }

    private void addTextProperty(ArrayNode properties, String name, boolean filterable, boolean searchable) {
        ObjectNode property = properties.addObject();
        property.put("name", name);
        property.putArray("dataType").add("text");
        property.put("indexFilterable", filterable);
        property.put("indexSearchable", searchable);
    }

    private String vectorLiteral(float[] vector) {
        StringBuilder value = new StringBuilder("[");
        for (int index = 0; index < vector.length; index++) {
            if (index > 0) {
                value.append(',');
            }
            value.append(Float.toString(vector[index]));
        }
        return value.append(']').toString();
    }

    private String graphQlString(String value) {
        try {
            // JSON string escaping is compatible with GraphQL string literals.
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Could not encode GraphQL string", e);
        }
    }

    private static String normalizeBaseUrl(String url) {
        if (url == null || url.isBlank()) {
            return "http://weaviate:8080";
        }
        return url.replaceAll("/+$", "");
    }
}
