package com.agentic.rag.retrieval;

import com.agentic.rag.config.DatasetCatalog;
import com.agentic.rag.domain.Evidence;
import java.util.List;

/** One retrieval stage. Implementations: DenseRetriever, LinearRetriever, LightRetriever (+ demo fixture). */
@FunctionalInterface
public interface Retriever {

    /**
     * Runs exactly one retrieval call for the original query using the selected dataset.
     *
     * @throws RetrievalException when the MCP tool, its response or its configuration is unusable
     */
    List<Evidence> search(String query, DatasetCatalog.DatasetEntry dataset);
}