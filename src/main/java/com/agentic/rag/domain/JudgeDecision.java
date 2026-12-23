package com.agentic.rag.domain;

import java.util.List;

/** Validated evidence-sufficiency decision produced by the Judge node. */
public record JudgeDecision(
        boolean sufficient,
        String reason,
        List<String> missingInfo,
        List<Integer> supportingIds) {

    public JudgeDecision {
        reason = reason == null ? "" : reason;
        missingInfo = missingInfo == null ? List.of() : List.copyOf(missingInfo);
        supportingIds = supportingIds == null ? List.of() : List.copyOf(supportingIds);
    }
}