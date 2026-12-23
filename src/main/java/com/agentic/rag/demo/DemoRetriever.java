package com.agentic.rag.demo;

import com.agentic.rag.config.DatasetCatalog;
import com.agentic.rag.domain.Evidence;
import com.agentic.rag.domain.Stage;
import com.agentic.rag.retrieval.RetrievalException;
import com.agentic.rag.retrieval.Retriever;
import java.util.List;

/** Demo-mode fixed retriever. The workflow, compression and validation code paths are shared. */
public class DemoRetriever implements Retriever {

    private final Stage stage;

    public DemoRetriever(Stage stage) {
        this.stage = stage;
    }

    @Override
    public List<Evidence> search(String query, DatasetCatalog.DatasetEntry dataset) {
        DemoScenario scenario = DemoScenario.fromQuery(query);
        if (scenario == DemoScenario.DEPENDENCY_FAILURE) {
            if (stage == Stage.DENSE) {
                throw new RetrievalException("DEMO_DENSE_FAILURE", "模拟 Dense 检索依赖不可用");
            }
            if (stage == Stage.LIGHT) {
                throw new RetrievalException("DEMO_LIGHT_FAILURE", "模拟 LightRAG local 检索依赖不可用");
            }
        }
        return DemoFixtures.evidence(stage, scenario, dataset);
    }
}