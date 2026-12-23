package com.agentic.rag.model;

/** Executes the Judge role (AgentScope ReActAgent in live mode, fixed responses in demo). */
@FunctionalInterface
public interface JudgeGateway {

    /**
     * @param userPrompt numbered-query message built by {@link EvidenceJudge}
     * @return raw model text (expected to contain a JSON object)
     */
    String judge(String userPrompt);
}