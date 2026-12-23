package com.agentic.rag.domain;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** One entry in the per-request execution trace. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record StageEvent(
        Stage stage,
        String node,
        String tool,
        long elapsedMs,
        Integer evidenceCount,
        Boolean sufficient,
        String reason,
        List<String> missingInfo,
        Integer keptCount,
        Boolean skipped,
        String errorCode,
        String message) {

    public static StageEvent retrieve(
            Stage stage, String tool, long elapsedMs, int evidenceCount, String errorCode, String message) {
        return new StageEvent(
                stage, "retrieve", tool, elapsedMs, evidenceCount, null, null, null, null, null, errorCode, message);
    }

    public static StageEvent judge(
            Stage stage,
            long elapsedMs,
            boolean sufficient,
            String reason,
            List<String> missingInfo,
            boolean skipped,
            String errorCode,
            String message) {
        List<String> missing = missingInfo == null || missingInfo.isEmpty() ? null : List.copyOf(missingInfo);
        return new StageEvent(
                stage,
                "judge",
                null,
                elapsedMs,
                null,
                sufficient,
                reason,
                missing,
                null,
                skipped ? Boolean.TRUE : null,
                errorCode,
                message);
    }

    public static StageEvent compress(Stage stage, long elapsedMs, int keptCount) {
        return new StageEvent(
                stage, "compress", null, elapsedMs, null, null, null, null, keptCount, null, null, null);
    }

    public static StageEvent answer(Stage stage, long elapsedMs, String errorCode, String message) {
        return new StageEvent(
                stage, "answer", null, elapsedMs, null, null, null, null, null, null, errorCode, message);
    }
}