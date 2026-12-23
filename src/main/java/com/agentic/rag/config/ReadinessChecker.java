package com.agentic.rag.config;

import com.agentic.rag.workflow.RagCommand;
import java.util.List;

/** Checks required configuration / resources before running a request. */
public interface ReadinessChecker {

    /**
     * @return human-readable descriptions of each missing item (empty when ready)
     */
    List<String> missingItems(RagCommand command);
}