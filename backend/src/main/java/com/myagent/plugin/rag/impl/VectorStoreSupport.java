package com.myagent.plugin.rag.impl;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Shared value handling for HTTP-backed vector stores.
 */
final class VectorStoreSupport {

    private VectorStoreSupport() {
    }

    static UUID toStableUuid(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Vector record id must not be blank");
        }
        return UUID.nameUUIDFromBytes(("myagent-rag:" + id).getBytes(StandardCharsets.UTF_8));
    }

    static void validateVector(float[] vector, int dimension, String operation) {
        int actualDimension = vector == null ? 0 : vector.length;
        if (actualDimension != dimension) {
            throw new IllegalArgumentException("RAG " + operation + " vector dimension mismatch: expected "
                    + dimension + ", got " + actualDimension);
        }
        for (float value : vector) {
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException("RAG " + operation + " vector contains a non-finite value");
            }
        }
    }

    static int normalizeTopK(int topK, int maxTopK) {
        return Math.max(1, Math.min(topK, Math.max(1, maxTopK)));
    }

    static double effectiveThreshold(Double requestedThreshold, double defaultThreshold) {
        return clamp(requestedThreshold == null ? defaultThreshold : requestedThreshold);
    }

    static double normalizeCosineSimilarity(double score) {
        return clamp(score);
    }

    static double normalizeCosineDistance(double distance) {
        return clamp(1.0 - distance);
    }

    static double clamp(double value) {
        if (!Double.isFinite(value)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, value));
    }

    static Map<String, String> copyMetadata(Map<String, String> metadata) {
        Map<String, String> copy = new LinkedHashMap<>();
        if (metadata == null) {
            return copy;
        }
        for (Map.Entry<String, String> entry : metadata.entrySet()) {
            if (entry.getKey() != null && !entry.getKey().isBlank()) {
                copy.put(entry.getKey(), entry.getValue() == null ? "" : entry.getValue());
            }
        }
        return copy;
    }
}
