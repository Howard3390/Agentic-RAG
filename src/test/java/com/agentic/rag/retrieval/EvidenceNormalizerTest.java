package com.agentic.rag.retrieval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.agentic.rag.domain.Evidence;
import com.agentic.rag.domain.Stage;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EvidenceNormalizerTest {

    @Test
    void denseChunksAreNormalizedWithDensePrefixAndReference() {
        Map<String, Object> payload = Map.of(
                "status", "success",
                "data", Map.of("chunks", List.of(Map.of(
                        "content", "hello",
                        "chunk_id", "chunk-001",
                        "file_path", "hotpotqa/doc-001",
                        "reference_id", "1"))),
                "metadata", Map.of("query_mode", "naive"));
        List<Evidence> evidence = EvidenceNormalizer.normalizeChunks(payload);
        assertEquals(1, evidence.size());
        Evidence item = evidence.get(0);
        assertEquals("dense:chunk-001", item.evidenceId());
        assertEquals("hello", item.content());
        assertEquals("chunk-001", item.sourceId());
        assertEquals("hotpotqa/doc-001", item.sourceRef());
        assertEquals(Stage.DENSE, item.retrievalStage());
        assertEquals("1", item.referenceId());
    }

    @Test
    void denseAcceptsMissingQueryModeAndOptionalReference() {
        Map<String, Object> payload = Map.of(
                "status", "success",
                "data", Map.of("chunks", List.of(Map.of(
                        "content", "hello", "chunk_id", "c1", "file_path", "doc"))));
        List<Evidence> evidence = EvidenceNormalizer.normalizeChunks(payload);
        assertEquals(1, evidence.size());
        assertNull(evidence.get(0).referenceId());
    }

    @Test
    void denseRejectsMissingSourceAndUnexpectedModes() {
        RetrievalException missing = assertThrows(RetrievalException.class, () -> EvidenceNormalizer.normalizeChunks(Map.of(
                "status", "success",
                "data", Map.of("chunks", List.of(Map.of("content", "text", "chunk_id", "chunk-001"))),
                "metadata", Map.of("query_mode", "naive"))));
        assertEquals("RETRIEVAL_INVALID_DATA", missing.code());

        RetrievalException mode = assertThrows(RetrievalException.class, () -> EvidenceNormalizer.normalizeChunks(Map.of(
                "status", "success",
                "data", Map.of("chunks", List.of()),
                "metadata", Map.of("query_mode", "global"))));
        assertEquals("RETRIEVAL_MODE_MISMATCH", mode.code());

        RetrievalException status = assertThrows(RetrievalException.class, () -> EvidenceNormalizer.normalizeChunks(Map.of(
                "status", "failure", "message", "boom at C:\\Users\\private\\index and sk-secret123456")));
        assertEquals("RETRIEVAL_STATUS_ERROR", status.code());
        assertTrue(!status.getMessage().contains("C:\\Users"));
        assertTrue(!status.getMessage().contains("sk-secret"));
    }

    @Test
    void linearPassagesAppendChunkIndexAndUseLinearPrefix() {
        Map<String, Object> payload = Map.of(
                "status", "success",
                "passages", List.of(Map.of(
                        "content", "passage",
                        "source_id", "src-1",
                        "source_ref", "linear/doc-001",
                        "chunk_index", 4)));
        List<Evidence> evidence = EvidenceNormalizer.normalizePassages(payload);
        assertEquals(1, evidence.size());
        Evidence item = evidence.get(0);
        assertEquals("linear:src-1", item.evidenceId());
        assertEquals("linear/doc-001#chunk=4", item.sourceRef());
        assertEquals("4", item.referenceId());
        assertEquals(Stage.LINEAR, item.retrievalStage());
    }

    @Test
    void linearHandlesMissingChunkIndexLikePython() {
        Map<String, Object> payload = Map.of(
                "status", "success",
                "passages", List.of(Map.of(
                        "content", "passage", "source_id", "src-1", "source_ref", "linear/doc-001")));
        Evidence item = EvidenceNormalizer.normalizePassages(payload).get(0);
        assertEquals("linear/doc-001#chunk=None", item.sourceRef());
        assertNull(item.referenceId());
    }

    @Test
    void linearRejectsInvalidPassages() {
        RetrievalException missing = assertThrows(RetrievalException.class, () -> EvidenceNormalizer.normalizePassages(Map.of(
                "status", "success",
                "passages", List.of(Map.of("content", "passage", "source_id", "p1")))));
        assertEquals("RETRIEVAL_INVALID_DATA", missing.code());

        RetrievalException status = assertThrows(RetrievalException.class, () -> EvidenceNormalizer.normalizePassages(Map.of(
                "status", "error", "error", "failed at /home/user/private/ner.json")));
        assertEquals("RETRIEVAL_STATUS_ERROR", status.code());
        assertTrue(!status.getMessage().contains("/home/user"));
    }

    @Test
    void localResponseNormalizesEntitiesRelationshipsThenChunks() {
        Map<String, Object> payload = localPayload("local");
        List<Evidence> evidence = EvidenceNormalizer.normalizeLocalChunks(payload);
        assertEquals(3, evidence.size());

        Evidence entity = evidence.get(0);
        assertEquals("light:entity:Joseph Glidden", entity.evidenceId());
        assertEquals("Entity: Joseph Glidden\nDescription: Born January 18, 1813.", entity.content());
        assertEquals("entity:Joseph Glidden", entity.sourceId());
        assertEquals("hotpotqa/doc-1", entity.sourceRef());
        assertEquals("chunk-source", entity.referenceId());
        assertEquals(Stage.LIGHT, entity.retrievalStage());

        Evidence relation = evidence.get(1);
        assertEquals("light:relationship:Joseph Glidden:Barbed Wire", relation.evidenceId());
        assertEquals("Relationship: Joseph Glidden -> Barbed Wire\nDescription: Invented barbed wire.", relation.content());
        assertEquals("relationship:Joseph Glidden:Barbed Wire", relation.sourceId());
        assertEquals("hotpotqa/doc-2", relation.sourceRef());
        assertEquals("chunk-relation", relation.referenceId());

        Evidence chunk = evidence.get(2);
        assertEquals("light:c1", chunk.evidenceId());
        assertEquals("George V was born in 1865.", chunk.content());
        assertEquals("c1", chunk.sourceId());
        assertEquals("hotpotqa/doc-1", chunk.sourceRef());
        assertEquals("7", chunk.referenceId());
    }

    @Test
    void localDefaultsSourceRefAndSkipsIncompleteGraphItems() {
        Map<String, Object> entity = new LinkedHashMap<>();
        entity.put("entity_name", "No Source");
        entity.put("description", "desc");
        Map<String, Object> relation = new LinkedHashMap<>();
        relation.put("src_id", "A");
        relation.put("tgt_id", "B");
        relation.put("description", "rel");
        Map<String, Object> payload = Map.of(
                "status", "success",
                "metadata", Map.of("query_mode", "local"),
                "data", Map.of(
                        "entities", List.of(entity, Map.of("entity_name", " ", "description", "skipped")),
                        "relationships", List.of(relation, Map.of("src_id", "only-src")),
                        "chunks", List.of()));
        List<Evidence> evidence = EvidenceNormalizer.normalizeLocalChunks(payload);
        assertEquals(2, evidence.size());
        assertEquals("LightRAG graph", evidence.get(0).sourceRef());
        assertNull(evidence.get(0).referenceId());
        assertEquals("LightRAG graph", evidence.get(1).sourceRef());
    }

    @Test
    void localRequiresLocalModeAndValidSources() {
        RetrievalException mode = assertThrows(
                RetrievalException.class, () -> EvidenceNormalizer.normalizeLocalChunks(localPayload("naive")));
        assertEquals("RETRIEVAL_MODE_MISMATCH", mode.code());

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", "success");
        payload.put("metadata", Map.of("query_mode", "local"));
        payload.put("data", Map.of(
                "entities", List.of(),
                "relationships", List.of(),
                "chunks", List.of(Map.of("content", "text", "chunk_id", "c1"))));
        RetrievalException missing = assertThrows(
                RetrievalException.class, () -> EvidenceNormalizer.normalizeLocalChunks(payload));
        assertEquals("RETRIEVAL_INVALID_DATA", missing.code());

        RetrievalException invalidEntity = assertThrows(RetrievalException.class, () -> {
            Map<String, Object> bad = new LinkedHashMap<>();
            bad.put("status", "success");
            bad.put("metadata", Map.of("query_mode", "local"));
            bad.put("data", Map.of(
                    "entities", List.of("not-a-map"),
                    "relationships", List.of(),
                    "chunks", List.of()));
            EvidenceNormalizer.normalizeLocalChunks(bad);
        });
        assertEquals("RETRIEVAL_INVALID_DATA", invalidEntity.code());
    }

    private static Map<String, Object> localPayload(String mode) {
        Map<String, Object> entity = new LinkedHashMap<>();
        entity.put("entity_name", "Joseph Glidden");
        entity.put("description", "Born January 18, 1813.");
        entity.put("source_id", "chunk-source");
        entity.put("file_path", "hotpotqa/doc-1");
        Map<String, Object> relation = new LinkedHashMap<>();
        relation.put("src_id", "Joseph Glidden");
        relation.put("tgt_id", "Barbed Wire");
        relation.put("description", "Invented barbed wire.");
        relation.put("source_id", "chunk-relation");
        relation.put("file_path", "hotpotqa/doc-2");
        Map<String, Object> chunk = new LinkedHashMap<>();
        chunk.put("chunk_id", "c1");
        chunk.put("content", "George V was born in 1865.");
        chunk.put("file_path", "hotpotqa/doc-1");
        chunk.put("reference_id", "7");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", "success");
        payload.put("metadata", Map.of("query_mode", mode));
        payload.put("data", Map.of(
                "entities", List.of(entity),
                "relationships", List.of(relation),
                "chunks", List.of(chunk)));
        return payload;
    }
}