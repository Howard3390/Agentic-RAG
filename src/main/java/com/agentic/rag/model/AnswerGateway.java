package com.agentic.rag.model;

/** Executes the Answer role (AgentScope ReActAgent in live mode, fixed responses in demo). */
@FunctionalInterface
public interface AnswerGateway {

    /**
     * @param userPrompt numbered-query message built by {@link GroundedAnswerService}
     * @return raw model text containing Chinese answer with [n] citations
     */
    String answer(String userPrompt);
}