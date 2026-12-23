package com.agentic.rag.model;

import java.util.List;

/**
 * JSON schema class passed to AgentScope {@code ReActAgent.call(msgs, Class, context)} so the
 * Judge role uses the framework's structured output (native {@code response_format} with
 * automatic fallback). The raw map is still validated by {@link EvidenceJudge}.
 */
public record JudgeStructuredResponse(
        Boolean sufficient,
        String reason,
        List<String> missing_info,
        List<Integer> supporting_ids) {}