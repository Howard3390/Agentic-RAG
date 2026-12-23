package com.agentic.rag.retrieval;

import com.agentic.rag.config.DatasetCatalog;
import com.agentic.rag.config.RagProperties;
import com.agentic.rag.domain.Evidence;
import com.agentic.rag.mcp.McpInvocation;
import com.agentic.rag.mcp.McpToolInvoker;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * LightRAG local stage: LIGHTRAG_PYTHON runs {@code lightrag_local.py}, tool
 * {@code search_local}. The child process receives the embedding config file and the QA model
 * settings needed for local keyword extraction (kept distinct from embedding settings).
 */
public class LightRetriever implements Retriever {

    public static final String SCRIPT_NAME = "lightrag_local.py";
    public static final String TOOL_NAME = "search_local";

    private final RagProperties properties;
    private final McpToolInvoker invoker;

    public LightRetriever(RagProperties properties, McpToolInvoker invoker) {
        this.properties = properties;
        this.invoker = invoker;
    }

    @Override
    public List<Evidence> search(String query, DatasetCatalog.DatasetEntry dataset) {
        String q = RetrieverSupport.requireQuery(query);
        RagProperties.Mcp mcp = properties.getMcp();
        RagProperties.StageConfig config = mcp.getLight();
        String python = RetrieverSupport.requireExecutable(
                mcp.getLightragPython(), "Light", "LIGHTRAG_PYTHON");
        String sourceDir = RetrieverSupport.requireText(
                mcp.getLightragSourceDir(), "Light", "LIGHTRAG_SOURCE_DIR");
        String indexRoot = RetrieverSupport.requireText(
                mcp.getLightragIndexRoot(), "Light", "LIGHTRAG_INDEX_ROOT");
        String envFile = RetrieverSupport.requireText(
                mcp.getLightragEnvFile(), "Light", "LIGHTRAG_ENV_FILE");
        String script = RetrieverSupport.scriptPath(mcp, config.getScript(), SCRIPT_NAME, "Light");

        Path indexDir = Path.of(indexRoot).toAbsolutePath().normalize()
                .resolve(dataset.lightragDir())
                .resolve("index");
        Map<String, String> env = RetrieverSupport.basePythonEnv();
        env.put("LIGHTRAG_SOURCE_DIR", RetrieverSupport.absoluteIfPresent(sourceDir));
        env.put("LIGHTRAG_INDEX_DIR", indexDir.toString());
        env.put("LIGHTRAG_ENV_FILE", RetrieverSupport.absoluteIfPresent(envFile));

        RagProperties.Llm llm = properties.getLlm();
        String llmEnvFile = llm.getEnvFile() == null ? "" : llm.getEnvFile().trim();
        if (!llmEnvFile.isEmpty()) {
            Path resolved = Path.of(llmEnvFile).toAbsolutePath().normalize();
            if (Files.isRegularFile(resolved)) {
                env.put("AGENTIC_RAG_LLM_ENV_FILE", resolved.toString());
            }
        }
        if (llm.getApiKey() != null && !llm.getApiKey().isBlank()) {
            env.put("AGENTIC_RAG_LLM_API_KEY", llm.getApiKey().trim());
        }
        if (llm.getBaseUrl() != null && !llm.getBaseUrl().isBlank()) {
            env.put("AGENTIC_RAG_LLM_BASE_URL", llm.getBaseUrl().trim());
        }
        if (llm.getModel() != null && !llm.getModel().isBlank()) {
            env.put("AGENTIC_RAG_LLM_MODEL", llm.getModel().trim());
        }

        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("query", q);
        arguments.put("top_k", positiveOrDefault(config.getTopK(), 40));
        arguments.put("chunk_top_k", positiveOrDefault(config.getChunkTopK(), 10));
        arguments.put("max_total_tokens", positiveOrDefault(config.getMaxTotalTokens(), 30000));

        McpInvocation invocation = new McpInvocation(
                "lightrag-local",
                python,
                List.of(script),
                env,
                TOOL_NAME,
                arguments,
                Duration.ofMillis(config.getTimeoutMs() > 0 ? config.getTimeoutMs() : 240_000L));
        Map<String, Object> payload = invoker.invoke(invocation);
        return EvidenceNormalizer.normalizeLocalChunks(payload);
    }

    private static int positiveOrDefault(Integer value, int fallback) {
        return value != null && value > 0 ? value : fallback;
    }
}