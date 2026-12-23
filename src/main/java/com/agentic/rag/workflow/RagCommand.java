package com.agentic.rag.workflow;

import com.agentic.rag.config.DatasetCatalog;
import com.agentic.rag.domain.Stage;

/** Validated request parameters handed to the workflow. */
public record RagCommand(
        String query, DatasetCatalog.DatasetEntry dataset, Stage maxStage, boolean retrieveOnly) {}