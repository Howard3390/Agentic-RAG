package com.agentic.rag.api;

import jakarta.validation.constraints.NotBlank;

/** POST /api/rag/ask request body. Null optional fields receive their documented defaults. */
public record RagRequest(
        @NotBlank(message = "query 不能为空") String query,
        String dataset,
        String maxStage,
        Boolean retrieveOnly) {

    public RagRequest {
        if (dataset == null) {
            dataset = "hotpotqa";
        }
        if (maxStage == null) {
            maxStage = "light";
        }
        if (retrieveOnly == null) {
            retrieveOnly = false;
        }
    }
}