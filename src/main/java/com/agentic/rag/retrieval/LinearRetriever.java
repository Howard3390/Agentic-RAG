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
 * LinearRAG stage: MCP_PYTHON runs the bridge script {@code linearrag.py}, tool
 * {@code search_linear}. The bridge starts the separate worker through LINEARRAG_PYTHON and
 * appends the dataset name to LINEARRAG_CACHE_DIR itself.
 */
public class LinearRetriever implements Retriever {

    public static final String SCRIPT_NAME = "linearrag.py";
    public static final String TOOL_NAME = "search_linear";

    private final RagProperties properties;
    private final McpToolInvoker invoker;

    public LinearRetriever(RagProperties properties, McpToolInvoker invoker) {
        this.properties = properties;
        this.invoker = invoker;
    }

    @Override
    public List<Evidence> search(String query, DatasetCatalog.DatasetEntry dataset) {
        String q = RetrieverSupport.requireQuery(query);
        RagProperties.Mcp mcp = properties.getMcp();
        RagProperties.StageConfig config = mcp.getLinear();
        String python = RetrieverSupport.requireExecutable(mcp.getPython(), "Linear", "MCP_PYTHON");
        String linearragPython = RetrieverSupport.requireExecutable(
                mcp.getLinearragPython(), "Linear", "LINEARRAG_PYTHON");
        String linearragRoot = RetrieverSupport.requireText(
                mcp.getLinearragRoot(), "Linear", "LINEARRAG_ROOT");
        String script = RetrieverSupport.scriptPath(mcp, config.getScript(), SCRIPT_NAME, "Linear");
        String cacheDir = mcp.getLinearragCacheDir() == null || mcp.getLinearragCacheDir().isBlank()
                ? Path.of(System.getProperty("user.dir", ".")).toAbsolutePath().resolve("cache").resolve("linearrag").toString()
                : RetrieverSupport.absoluteIfPresent(mcp.getLinearragCacheDir());

        Map<String, String> env = RetrieverSupport.basePythonEnv();
        env.put("LINEARRAG_ROOT", RetrieverSupport.absoluteIfPresent(linearragRoot));
        env.put("LINEARRAG_PYTHON", linearragPython);
        env.put("LINEARRAG_CACHE_DIR", cacheDir);

        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("query", q);
        arguments.put("dataset", dataset.linearName());
        arguments.put("top_k", config.getTopK() != null && config.getTopK() > 0 ? config.getTopK() : 10);

        McpInvocation invocation = new McpInvocation(
                "linearrag",
                python,
                List.of(script),
                env,
                TOOL_NAME,
                arguments,
                Duration.ofMillis(config.getTimeoutMs() > 0 ? config.getTimeoutMs() : 200_000L));
        Map<String, Object> payload = invoker.invoke(invocation);
        return EvidenceNormalizer.normalizePassages(payload);
    }
}