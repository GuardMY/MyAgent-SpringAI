package com.myagent.plugin.rag.impl;

import com.myagent.config.RagConfig;
import com.myagent.plugin.rag.VectorStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import redis.clients.jedis.JedisPooled;
import redis.clients.jedis.search.*;
import redis.clients.jedis.search.schemafields.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Redis Stack (RediSearch) 向量存储实现
 *
 * 基于 HNSW 算法的近似最近邻搜索 (ANN/KNN)。
 * 向量以 FLOAT32 小端序字节数组存储在 Redis Hash 中。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "myagent.rag.embedding.provider")
public class RedisVectorStore implements VectorStore {

    private final JedisPooled jedis;
    private final RagConfig ragConfig;
    private final String indexName;
    private final String keyPrefix;
    private final int dimension;

    public RedisVectorStore(JedisPooled jedis, RagConfig ragConfig) {
        this.jedis = jedis;
        this.ragConfig = ragConfig;
        this.indexName = ragConfig.getRedis().getIndexName();
        this.keyPrefix = ragConfig.getRedis().getKeyPrefix();
        this.dimension = ragConfig.getEmbedding().getDimension();
        ensureIndexExists();
    }

    @Override
    public void insert(String id, float[] vector, Map<String, String> metadata) {
        String key = keyPrefix + id;
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);

        Map<byte[], byte[]> hash = new HashMap<>();
        hash.put("content".getBytes(StandardCharsets.UTF_8),
                metadata.getOrDefault("content", "").getBytes(StandardCharsets.UTF_8));
        hash.put("kb_id".getBytes(StandardCharsets.UTF_8),
                metadata.getOrDefault("kb_id", "").getBytes(StandardCharsets.UTF_8));
        hash.put("doc_id".getBytes(StandardCharsets.UTF_8),
                metadata.getOrDefault("doc_id", "").getBytes(StandardCharsets.UTF_8));
        hash.put("chunk_index".getBytes(StandardCharsets.UTF_8),
                metadata.getOrDefault("chunk_index", "0").getBytes(StandardCharsets.UTF_8));
        hash.put("vector".getBytes(StandardCharsets.UTF_8),
                floatsToBytes(vector));

        jedis.hset(keyBytes, hash);
        log.debug("RedisVectorStore: inserted key={}, dim={}", key, vector.length);
    }

    @Override
    public void batchInsert(List<VectorRecord> records) {
        if (records == null || records.isEmpty()) return;
        for (VectorRecord rec : records) {
            insert(rec.id(), rec.vector(), rec.metadata());
        }
        log.info("RedisVectorStore: batch inserted {} records", records.size());
    }

    @Override
    public List<SearchResult> search(float[] queryVector, int topK, Map<String, String> filter) {
        int k = Math.max(1, Math.min(topK, ragConfig.getRetrieval().getMaxTopK()));
        double threshold = ragConfig.getRetrieval().getSimilarityThreshold();
        byte[] blob = floatsToBytes(queryVector);

        try {
            String filterStr = buildFilter(filter);

            Query q = new Query(filterStr.isEmpty() ? "*" : filterStr);
            q.addParam("vec", blob);
            q.addParam("K", k);
            q.limit(0, k);
            q.dialect(2);

            var sr = jedis.ftSearch(indexName, q);
            return convertResults(sr, threshold);

        } catch (Exception e) {
            log.error("RedisVectorStore: search failed: {}", e.getMessage(), e);
            return List.of();
        }
    }

    @Override
    public List<SearchResult> hybridSearch(float[] queryVector, String keyword, int topK) {
        int k = Math.max(1, Math.min(topK, ragConfig.getRetrieval().getMaxTopK()));
        double threshold = ragConfig.getRetrieval().getSimilarityThreshold();
        byte[] blob = floatsToBytes(queryVector);

        try {
            String textFilter = (keyword != null && !keyword.isBlank())
                    ? "@content:" + escapeQuery(keyword)
                    : "*";

            Query q = new Query(textFilter);
            q.addParam("vec", blob);
            q.addParam("K", k);
            q.limit(0, k);
            q.dialect(2);

            var sr = jedis.ftSearch(indexName, q);
            return convertResults(sr, threshold);

        } catch (Exception e) {
            log.error("RedisVectorStore: hybrid search failed: {}", e.getMessage(), e);
            return List.of();
        }
    }

    @Override
    public void delete(String id) {
        String key = keyPrefix + id;
        jedis.del(key);
        log.debug("RedisVectorStore: deleted key={}", key);
    }

    @Override
    public void clear() {
        var keys = jedis.keys(keyPrefix + "*");
        if (keys != null && !keys.isEmpty()) {
            jedis.del(keys.toArray(new String[0]));
        }
        log.info("RedisVectorStore: cleared all keys with prefix {}", keyPrefix);
    }

    @Override
    public long count() {
        var keys = jedis.keys(keyPrefix + "*");
        return keys != null ? keys.size() : 0;
    }

    @Override
    public String getStoreName() {
        return "Redis Stack (RediSearch HNSW)";
    }

    // ─── Private helpers ────────────────────────────────────────────

    private void ensureIndexExists() {
        try {
            var indexes = jedis.ftList();
            if (!indexes.contains(indexName)) {
                createIndex();
            } else {
                log.info("RedisVectorStore: index '{}' already exists", indexName);
            }
        } catch (Exception e) {
            log.info("RedisVectorStore: RediSearch module unavailable, attempting index creation: {}",
                    e.getMessage());
            createIndex();
        }
    }

    private void createIndex() {
        log.info("RedisVectorStore: creating RediSearch index '{}' (dim={})",
                indexName, dimension);
        try {
            jedis.ftCreate(indexName,
                    FTCreateParams.createParams()
                            .on(IndexDataType.HASH)
                            .addPrefix(keyPrefix),
                    TextField.of("$.content").as("content"),
                    TagField.of("$.kb_id").as("kb_id"),
                    TagField.of("$.doc_id").as("doc_id"),
                    NumericField.of("$.chunk_index").as("chunk_index"),
                    VectorField.builder()
                            .fieldName("$.vector")
                            .as("vector")
                            .algorithm(VectorField.VectorAlgorithm.HNSW)
                            .addAttribute("TYPE", "FLOAT32")
                            .addAttribute("DIM", String.valueOf(dimension))
                            .addAttribute("DISTANCE_METRIC", "COSINE")
                            .build()
            );
            log.info("RedisVectorStore: index '{}' created successfully", indexName);
        } catch (Exception e) {
            log.warn("RedisVectorStore: failed to create index (may already exist): {}",
                    e.getMessage());
        }
    }

    private List<SearchResult> convertResults(
            redis.clients.jedis.search.SearchResult sr, double threshold) {
        if (sr == null || sr.getDocuments() == null) return List.of();

        return sr.getDocuments().stream()
                .map(doc -> {
                    double score = 1.0 - Double.parseDouble(
                            doc.getString("__vector_score"));
                    Map<String, String> meta = new HashMap<>();
                    meta.put("content", Objects.toString(doc.getString("content"), ""));
                    meta.put("kb_id", Objects.toString(doc.getString("kb_id"), ""));
                    meta.put("doc_id", Objects.toString(doc.getString("doc_id"), ""));
                    meta.put("chunk_index", Objects.toString(doc.getString("chunk_index"), "0"));
                    return new SearchResult(doc.getId(), score, meta);
                })
                .filter(r -> r.score() >= threshold)
                .collect(Collectors.toList());
    }

    private String buildFilter(Map<String, String> filter) {
        if (filter == null || filter.isEmpty()) return "";

        List<String> parts = new ArrayList<>();
        if (filter.containsKey("kb_id") && !filter.get("kb_id").isBlank()) {
            parts.add("@kb_id:{" + filter.get("kb_id") + "}");
        }
        if (filter.containsKey("doc_id") && !filter.get("doc_id").isBlank()) {
            parts.add("@doc_id:{" + filter.get("doc_id") + "}");
        }
        return String.join(" ", parts);
    }

    /**
     * float[] → FLOAT32 小端序字节数组
     */
    private byte[] floatsToBytes(float[] vector) {
        ByteBuffer buffer = ByteBuffer.allocate(vector.length * Float.BYTES);
        buffer.order(ByteOrder.LITTLE_ENDIAN);
        for (float v : vector) {
            buffer.putFloat(v);
        }
        return buffer.array();
    }

    private String escapeQuery(String keyword) {
        return keyword.replaceAll("([@!{}()|\\-\\[\\]\"~*?&^:])", "\\\\$1");
    }
}
