package com.agentic.rag.domain;

/**
 * Normalized retrieval evidence. {@code referenceId} is optional and may be null.
 * {@code retrievalStage} records the stage that produced the evidence.
 */
public record Evidence(
        String evidenceId,
        String content,
        String sourceId,
        String sourceRef,
        Stage retrievalStage,
        String referenceId) {

    public Evidence(String evidenceId, String content, String sourceId, String sourceRef, Stage retrievalStage) {
        this(evidenceId, content, sourceId, sourceRef, retrievalStage, null);
    }

    public Evidence withContent(String newContent) {
        return new Evidence(evidenceId, newContent, sourceId, sourceRef, retrievalStage, referenceId);
    }
}