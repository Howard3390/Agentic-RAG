package com.agentic.rag.retrieval;

import com.agentic.rag.config.DatasetCatalog;
import com.agentic.rag.config.RagProperties;
import com.agentic.rag.domain.Evidence;
import com.agentic.rag.mcp.McpInvocation;
import com.agentic.rag.mcp.McpToolInvoker;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dense retrieval stage: LIGHTRAG_PYTHON runs {@code lightrag_dense.py}, tool
 * {@code search_dense} with {@code chunk_top_k} and {@code max_total_tokens}.
 */
public class DenseRetriever implements Retriever {

    public static final String SCRIPT_NAME = "lightrag_dense.py";
    public static final String TOOL_NAME = "search_dense";

    private final RagProperties properties;
    private final McpToolInvoker invoker;

    public DenseRetriever(RagProperties properties, McpToolInvoker invoker) {
        this.properties = properties;
        this.invoker = invoker;
    }

    @Override
    public List<Evidence> search(String query, DatasetCatalog.DatasetEntry dataset) {
        String q = RetrieverSupport.requireQuery(query);
        RagProperties.Mcp mcp = properties.getMcp();
        RagProperties.StageConfig config = mcp.getDense();
        String python = RetrieverSupport.requireExecutable(
                mcp.getLightragPython(), "Dense", "LIGHTRAG_PYTHON");
        String sourceDir = RetrieverSupport.requireText(
                mcp.getLightragSourceDir(), "Dense", "LIGHTRAG_SOURCE_DIR");
        String indexRoot = RetrieverSupport.requireText(
                mcp.getLightragIndexRoot(), "Dense", "LIGHTRAG_INDEX_ROOT");
        String envFile = RetrieverSupport.requireText(
                mcp.getLightragEnvFile(), "Dense", "LIGHTRAG_ENV_FILE");
        String script = RetrieverSupport.scriptPath(mcp, config.getScript(), SCRIPT_NAME, "Dense");

        Path indexDir = Path.of(indexRoot).toAbsolutePath().normalize()
                .resolve(dataset.lightragDir())
                .resolve("index");
        Map<String, String> env = RetrieverSupport.basePythonEnv();
        env.put("LIGHTRAG_SOURCE_DIR", RetrieverSupport.absoluteIfPresent(sourceDir));
        env.put("LIGHTRAG_INDEX_DIR", indexDir.toString());
        env.put("LIGHTRAG_ENV_FILE", RetrieverSupport.absoluteIfPresent(envFile));

        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("query", q);
        arguments.put("chunk_top_k", positiveOrDefault(config.getChunkTopK(), 10));
        arguments.put("max_total_tokens", positiveOrDefault(config.getMaxTotalTokens(), 20000));

        McpInvocation invocation = new McpInvocation(
                "lightrag-dense",
                python,
                List.of(script),
                env,
                TOOL_NAME,
                arguments,
                Duration.ofMillis(config.getTimeoutMs() > 0 ? config.getTimeoutMs() : 180_000L));
        Map<String, Object> payload = invoker.invoke(invocation);
        return EvidenceNormalizer.normalizeChunks(payload);
    }

    private static int positiveOrDefault(Integer value, int fallback) {
        return value != null && value > 0 ? value : fallback;
    }
}