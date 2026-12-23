package com.agentic.rag.retrieval;

import com.agentic.rag.domain.Stage;
import java.util.EnumMap;
import java.util.Map;

/** Holds the three stage retrievers; the workflow picks the current stage deterministically. */
public final class RetrieverRegistry {

    private final Map<Stage, Retriever> retrievers = new EnumMap<>(Stage.class);

    public RetrieverRegistry(Retriever dense, Retriever linear, Retriever light) {
        retrievers.put(Stage.DENSE, dense);
        retrievers.put(Stage.LINEAR, linear);
        retrievers.put(Stage.LIGHT, light);
    }

    public Retriever get(Stage stage) {
        return retrievers.get(stage);
    }
}