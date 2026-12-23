package com.agentic.rag.retrieval;

import com.agentic.rag.domain.Evidence;
import com.agentic.rag.domain.Stage;
import com.agentic.rag.util.ErrorSanitizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Normalizes retrieval payloads exactly like the old tools/{dense,linear,light}.py modules.
 */
public final class EvidenceNormalizer {

    public static final String DENSE_MODE = "naive";
    public static final String LOCAL_MODE = "local";

    private EvidenceNormalizer() {}

    // ---------------------------------------------------------------- dense

    public static List<Evidence> normalizeChunks(Map<String, Object> payload) {
        if (payload == null) {
            throw new RetrievalException("RETRIEVAL_INVALID_DATA", "LightRAG retrieval failed");
        }
        if (!"success".equals(payload.get("status"))) {
            String message = stringOrNull(payload.get("message"));
            throw new RetrievalException(
                    "RETRIEVAL_STATUS_ERROR",
                    sanitizeOrDefault(message, "LightRAG retrieval failed"));
        }
        Object data = payload.get("data");
        if (!(data instanceof Map<?, ?> dataMap) || !(dataMap.get("chunks") instanceof List<?> chunks)) {
            throw new RetrievalException("RETRIEVAL_INVALID_DATA", "LightRAG response has no data.chunks list");
        }
        Object metadataRaw = payload.get("metadata");
        Map<?, ?> metadata = Map.of();
        if (metadataRaw != null) {
            if (!(metadataRaw instanceof Map<?, ?> metadataMap)) {
                throw new RetrievalException("RETRIEVAL_INVALID_DATA", "LightRAG response has invalid metadata");
            }
            metadata = metadataMap;
        }
        Object mode = metadata.get("query_mode");
        if (mode != null && !DENSE_MODE.equals(mode)) {
            throw new RetrievalException("RETRIEVAL_MODE_MISMATCH", "Unexpected LightRAG mode");
        }
        List<Evidence> evidence = new ArrayList<>();
        for (Object entry : chunks) {
            if (!(entry instanceof Map<?, ?> chunk)) {
                continue;
            }
            String content = nonBlankString(chunk.get("content"));
            String chunkId = nonBlankString(chunk.get("chunk_id"));
            String filePath = nonBlankString(chunk.get("file_path"));
            if (content == null || chunkId == null || filePath == null) {
                throw new RetrievalException(
                        "RETRIEVAL_INVALID_DATA", "A retrieved chunk lacks content, chunk_id, or file_path");
            }
            String referenceId = chunk.get("reference_id") == null ? null : String.valueOf(chunk.get("reference_id"));
            evidence.add(
                    new Evidence(
                            "dense:" + chunkId, content, chunkId, filePath, Stage.DENSE, referenceId));
        }
        return evidence;
    }

    // ---------------------------------------------------------------- linear

    public static List<Evidence> normalizePassages(Map<String, Object> payload) {
        if (payload == null || !"success".equals(payload.get("status")) || !(payload.get("passages") instanceof List<?> passages)) {
            String error = payload == null ? null : stringOrNull(payload.get("error"));
            throw new RetrievalException(
                    "RETRIEVAL_STATUS_ERROR", sanitizeOrDefault(error, "LinearRAG retrieval failed"));
        }
        List<Evidence> evidence = new ArrayList<>();
        for (Object entry : passages) {
            if (!(entry instanceof Map<?, ?> passage)) {
                throw new RetrievalException("RETRIEVAL_INVALID_DATA", "LinearRAG passage is invalid");
            }
            String content = nonBlankString(passage.get("content"));
            String sourceId = nonBlankString(passage.get("source_id"));
            String sourceRef = nonBlankString(passage.get("source_ref"));
            if (content == null || sourceId == null || sourceRef == null) {
                throw new RetrievalException("RETRIEVAL_INVALID_DATA", "LinearRAG passage lacks content or source");
            }
            Object chunkIndex = passage.get("chunk_index");
            String indexText = chunkIndex == null ? "None" : String.valueOf(chunkIndex);
            String referenceId = chunkIndex == null ? null : String.valueOf(chunkIndex);
            evidence.add(
                    new Evidence(
                            "linear:" + sourceId,
                            content,
                            sourceId,
                            sourceRef + "#chunk=" + indexText,
                            Stage.LINEAR,
                            referenceId));
        }
        return evidence;
    }

    // ---------------------------------------------------------------- light (local)

    public static List<Evidence> normalizeLocalChunks(Map<String, Object> payload) {
        if (payload == null) {
            throw new RetrievalException("RETRIEVAL_INVALID_DATA", "LightRAG local retrieval failed");
        }
        if (!"success".equals(payload.get("status"))) {
            String message = stringOrNull(payload.get("message"));
            throw new RetrievalException(
                    "RETRIEVAL_STATUS_ERROR",
                    sanitizeOrDefault(message, "LightRAG local retrieval failed"));
        }
        Object data = payload.get("data");
        Object metadata = payload.get("metadata");
        if (!(data instanceof Map<?, ?> dataMap)
                || !(dataMap.get("entities") instanceof List<?> entities)
                || !(dataMap.get("relationships") instanceof List<?> relationships)
                || !(dataMap.get("chunks") instanceof List<?> chunks)) {
            throw new RetrievalException(
                    "RETRIEVAL_INVALID_DATA", "LightRAG local response lacks entity, relationship, or chunk data");
        }
        if (!(metadata instanceof Map<?, ?> metadataMap) || !LOCAL_MODE.equals(metadataMap.get("query_mode"))) {
            throw new RetrievalException("RETRIEVAL_MODE_MISMATCH", "LightRAG response is not from local mode");
        }
        List<Evidence> evidence = new ArrayList<>();
        for (Object entry : entities) {
            if (!(entry instanceof Map<?, ?> entity)) {
                throw new RetrievalException(
                        "RETRIEVAL_INVALID_DATA", "LightRAG local response contains an invalid entity");
            }
            String name = nonBlankString(entity.get("entity_name"));
            String description = nonBlankString(entity.get("description"));
            if (name == null || description == null) {
                continue;
            }
            String sourceRef = truthyStringOrDefault(entity.get("file_path"), "LightRAG graph");
            String referenceId = truthy(entity.get("source_id")) ? String.valueOf(entity.get("source_id")) : null;
            evidence.add(
                    new Evidence(
                            "light:entity:" + name,
                            "Entity: " + name + "\nDescription: " + description,
                            "entity:" + name,
                            sourceRef,
                            Stage.LIGHT,
                            referenceId));
        }
        for (Object entry : relationships) {
            if (!(entry instanceof Map<?, ?> relation)) {
                throw new RetrievalException(
                        "RETRIEVAL_INVALID_DATA", "LightRAG local response contains an invalid relationship");
            }
            String source = nonBlankString(relation.get("src_id"));
            String target = nonBlankString(relation.get("tgt_id"));
            String description = nonBlankString(relation.get("description"));
            if (source == null || target == null || description == null) {
                continue;
            }
            String sourceRef = truthyStringOrDefault(relation.get("file_path"), "LightRAG graph");
            String referenceId = truthy(relation.get("source_id")) ? String.valueOf(relation.get("source_id")) : null;
            evidence.add(
                    new Evidence(
                            "light:relationship:" + source + ":" + target,
                            "Relationship: " + source + " -> " + target + "\nDescription: " + description,
                            "relationship:" + source + ":" + target,
                            sourceRef,
                            Stage.LIGHT,
                            referenceId));
        }
        for (Object entry : chunks) {
            if (!(entry instanceof Map<?, ?> chunk)) {
                throw new RetrievalException(
                        "RETRIEVAL_INVALID_DATA", "LightRAG local response contains an invalid chunk");
            }
            String content = nonBlankString(chunk.get("content"));
            String chunkId = nonBlankString(chunk.get("chunk_id"));
            String filePath = nonBlankString(chunk.get("file_path"));
            if (content == null || chunkId == null || filePath == null) {
                throw new RetrievalException(
                        "RETRIEVAL_INVALID_DATA", "A local-mode chunk lacks content, chunk_id, or file_path");
            }
            String referenceId = chunk.get("reference_id") == null ? null : String.valueOf(chunk.get("reference_id"));
            evidence.add(
                    new Evidence(
                            "light:" + chunkId, content, chunkId, filePath, Stage.LIGHT, referenceId));
        }
        return evidence;
    }

    private static String nonBlankString(Object value) {
        if (value instanceof String text && !text.trim().isEmpty()) {
            return text;
        }
        return null;
    }

    private static String stringOrNull(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static boolean truthy(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof String text) {
            return !text.isEmpty();
        }
        if (value instanceof Boolean flag) {
            return flag;
        }
        if (value instanceof Number number) {
            return number.doubleValue() != 0.0;
        }
        if (value instanceof List<?> list) {
            return !list.isEmpty();
        }
        if (value instanceof Map<?, ?> map) {
            return !map.isEmpty();
        }
        return true;
    }

    private static String truthyStringOrDefault(Object value, String fallback) {
        return truthy(value) ? String.valueOf(value) : fallback;
    }

    private static String sanitizeOrDefault(String raw, String fallback) {
        String sanitized = ErrorSanitizer.sanitize(raw);
        return sanitized.isEmpty() ? fallback : sanitized;
    }
}