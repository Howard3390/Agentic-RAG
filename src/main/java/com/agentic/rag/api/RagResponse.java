package com.agentic.rag.api;

import com.agentic.rag.domain.StageEvent;
import java.util.List;

/**
 * Normal and dependency-error response body for POST /api/rag/ask. Normal results use status
 * {@code answered / insufficient / retrieved}; dependency errors use status {@code error} with
 * HTTP 502/504 and keep requestId plus available stage history.
 */
public record RagResponse(
        String requestId,
        String mode,
        String status,
        String query,
        String dataset,
        String maxStage,
        Boolean retrieveOnly,
        String currentStage,
        String answer,
        List<String> answerSourceIds,
        List<SourceItem> sources,
        List<String> missingInfo,
        List<StageEvent> stageHistory,
        long elapsedMs,
        String errorCode,
        String errorMessage,
        String failedStage) {

    public record SourceItem(
            int number, String sourceId, String sourceRef, String stage, String excerpt) {}

    public static RagResponse normal(
            String requestId,
            String mode,
            String status,
            String query,
            String dataset,
            String maxStage,
            boolean retrieveOnly,
            String currentStage,
            String answer,
            List<String> answerSourceIds,
            List<SourceItem> sources,
            List<String> missingInfo,
            List<StageEvent> stageHistory,
            long elapsedMs) {
        return new RagResponse(
                requestId,
                mode,
                status,
                query,
                dataset,
                maxStage,
                retrieveOnly,
                currentStage,
                answer,
                answerSourceIds == null ? List.of() : List.copyOf(answerSourceIds),
                sources == null ? List.of() : List.copyOf(sources),
                missingInfo == null ? List.of() : List.copyOf(missingInfo),
                stageHistory == null ? List.of() : List.copyOf(stageHistory),
                elapsedMs,
                null,
                null,
                null);
    }

    public static RagResponse error(
            String requestId,
            String mode,
            String query,
            String dataset,
            String maxStage,
            Boolean retrieveOnly,
            String currentStage,
            List<String> missingInfo,
            List<StageEvent> stageHistory,
            long elapsedMs,
            String errorCode,
            String errorMessage,
            String failedStage) {
        return new RagResponse(
                requestId,
                mode,
                "error",
                query,
                dataset,
                maxStage,
                retrieveOnly,
                currentStage,
                null,
                List.of(),
                List.of(),
                missingInfo == null ? List.of() : List.copyOf(missingInfo),
                stageHistory == null ? List.of() : List.copyOf(stageHistory),
                elapsedMs,
                errorCode,
                errorMessage,
                failedStage);
    }

    /** Convenience for 400/500 responses where no request state exists. */
    public static RagResponse invalid(String errorCode, String message) {
        return new RagResponse(
                null,
                null,
                "error",
                null,
                null,
                null,
                null,
                null,
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                0L,
                errorCode,
                message,
                null);
    }
}