package com.agentic.rag.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.agentic.rag.config.DatasetCatalog;
import com.agentic.rag.config.RagProperties;
import com.agentic.rag.domain.Evidence;
import com.agentic.rag.domain.Stage;
import com.agentic.rag.retrieval.DenseRetriever;
import com.agentic.rag.retrieval.LightRetriever;
import com.agentic.rag.retrieval.LinearRetriever;
import com.agentic.rag.retrieval.RetrievalException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Real Java -> Python stdio tests through the AgentScope MCP client. The copied fake MCP server
 * preserves the original dense fixture (chunk-001 / hotpotqa/doc-001) and adds linear/local,
 * error, timeout, child-worker and environment-echo modes.
 */
class McpStdioIntegrationTest {

    private static final String PROTOCOLS = "2024-11-05,2025-03-26,2025-06-18,2025-11-25";

    @TempDir
    Path tempDir;

    private static Path projectRoot() {
        return Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
    }

    private static String pythonExecutable() {
        String env = System.getenv("MCP_PYTHON");
        if (env != null && !env.isBlank()) {
            Path path = Path.of(env.trim());
            if (Files.isRegularFile(path)) {
                return path.toString();
            }
        }
        List<String> candidates = List.of(
                ".venv-mcp/Scripts/python.exe", ".venv-mcp/bin/python",
                ".venv/Scripts/python.exe", ".venv/bin/python");
        for (String candidate : candidates) {
            Path path = projectRoot().resolve(candidate);
            if (Files.isRegularFile(path)) {
                return path.toString();
            }
        }
        throw new IllegalStateException(
                "No MCP Python environment found. Create .venv-mcp and install mcp==2.3.0, or set MCP_PYTHON.");
    }

    private static Path fakeScript() {
        return projectRoot().resolve("tests").resolve("fake_mcp_server.py");
    }

    private RagProperties propsForFake(Path script, long timeoutMs) throws IOException {
        RagProperties props = new RagProperties();
        RagProperties.Mcp mcp = props.getMcp();
        String python = pythonExecutable();
        mcp.setPython(python);
        mcp.setLightragPython(python);
        mcp.setLinearragPython(python);
        Path envFile = Files.writeString(tempDir.resolve("lightrag.env"), "EMBEDDING_MODEL=fake\n", StandardCharsets.UTF_8);
        Path indexRoot = Files.createDirectories(tempDir.resolve("indexes"));
        Path sourceDir = Files.createDirectories(tempDir.resolve("lightrag-src"));
        Path linearRoot = Files.createDirectories(tempDir.resolve("linearroot"));
        mcp.setLightragSourceDir(sourceDir.toString());
        mcp.setLightragIndexRoot(indexRoot.toString());
        mcp.setLightragEnvFile(envFile.toString());
        mcp.setLinearragRoot(linearRoot.toString());
        mcp.setLinearragCacheDir(tempDir.resolve("cache").toString());
        mcp.setScriptsDir(tempDir.resolve("unused-scripts").toString());
        mcp.getDense().setScript(script.toString());
        mcp.getLinear().setScript(script.toString());
        mcp.getLight().setScript(script.toString());
        mcp.getDense().setTimeoutMs(timeoutMs);
        mcp.getLinear().setTimeoutMs(timeoutMs);
        mcp.getLight().setTimeoutMs(timeoutMs);
        props.getLlm().setModel("qa-model");
        props.getLlm().setBaseUrl("http://127.0.0.1:9/v1");
        props.getLlm().setApiKey("qa-key");
        props.getLlm().setEnvFile(envFile.toString());
        return props;
    }

    private static AgentScopeMcpToolInvoker invoker(int concurrency) {
        return new AgentScopeMcpToolInvoker(PROTOCOLS, concurrency);
    }

    @Test
    void denseUsesRealStdioAndPreservesOriginalFixture() throws Exception {
        RagProperties props = propsForFake(fakeScript(), 30_000);
        DenseRetriever dense = new DenseRetriever(props, invoker(4));
        List<Evidence> evidence = dense.search("who wrote it?", DatasetCatalog.require("hotpotqa"));
        assertEquals(1, evidence.size());
        Evidence item = evidence.get(0);
        assertEquals("dense:chunk-001", item.evidenceId());
        assertEquals("chunk-001", item.sourceId());
        assertEquals("hotpotqa/doc-001", item.sourceRef());
        assertEquals("Evidence for who wrote it?", item.content());
        assertEquals("1", item.referenceId());
        assertEquals(Stage.DENSE, item.retrievalStage());
    }

    @Test
    void linearAdapterNormalizesPassagesAndMapsDatasetNames() throws Exception {
        RagProperties props = propsForFake(fakeScript(), 30_000);
        LinearRetriever linear = new LinearRetriever(props, invoker(4));

        List<Evidence> twoWiki = linear.search("linear query", DatasetCatalog.require("2wikimultihopqa"));
        assertEquals(1, twoWiki.size());
        Evidence item = twoWiki.get(0);
        assertEquals("linear:passage-001", item.evidenceId());
        assertEquals("passage-001", item.sourceId());
        assertEquals("linear/doc-001#chunk=2", item.sourceRef());
        assertEquals("2", item.referenceId());
        assertEquals(Stage.LINEAR, item.retrievalStage());
        assertTrue(item.content().contains("dataset=2wikimultihop, top_k=10"), item.content());

        List<Evidence> music = linear.search("linear query", DatasetCatalog.require("musique"));
        assertTrue(music.get(0).content().contains("dataset=musique"));
        List<Evidence> hotpot = linear.search("linear query", DatasetCatalog.require("hotpotqa"));
        assertTrue(hotpot.get(0).content().contains("dataset=hotpotqa"));
    }

    @Test
    void lightAdapterNormalizesLocalGraphInEntityRelationshipChunkOrder() throws Exception {
        RagProperties props = propsForFake(fakeScript(), 30_000);
        LightRetriever light = new LightRetriever(props, invoker(4));
        List<Evidence> evidence = light.search("local query", DatasetCatalog.require("hotpotqa"));
        assertEquals(3, evidence.size());

        assertEquals("light:entity:Joseph Glidden", evidence.get(0).evidenceId());
        assertEquals("entity:Joseph Glidden", evidence.get(0).sourceId());
        assertEquals("hotpotqa/doc-1", evidence.get(0).sourceRef());
        assertEquals("chunk-source-e1", evidence.get(0).referenceId());
        assertTrue(evidence.get(0).content().startsWith("Entity: Joseph Glidden\nDescription: "));

        assertEquals("light:relationship:Joseph Glidden:Barbed Wire", evidence.get(1).evidenceId());
        assertEquals("relationship:Joseph Glidden:Barbed Wire", evidence.get(1).sourceId());
        assertEquals("hotpotqa/doc-2", evidence.get(1).sourceRef());
        assertEquals("chunk-source-r1", evidence.get(1).referenceId());
        assertTrue(evidence.get(1).content().contains(" -> "));

        assertEquals("light:c1", evidence.get(2).evidenceId());
        assertEquals("c1", evidence.get(2).sourceId());
        assertEquals("hotpotqa/doc-1", evidence.get(2).sourceRef());
        assertEquals("7", evidence.get(2).referenceId());
        assertTrue(evidence.stream().allMatch(item -> item.retrievalStage() == Stage.LIGHT));
    }

    @Test
    void childProcessEnvironmentIsIsolatedPerDatasetAndStage() throws Exception {
        RagProperties props = propsForFake(fakeScript(), 30_000);
        AgentScopeMcpToolInvoker invoker = invoker(4);
        DenseRetriever dense = new DenseRetriever(props, invoker);
        LightRetriever light = new LightRetriever(props, invoker);
        LinearRetriever linear = new LinearRetriever(props, invoker);

        Path hotpotIndex = tempDir.resolve("indexes").resolve("hotpotqa").resolve("index").toAbsolutePath().normalize();
        Path twoWikiIndex = tempDir.resolve("indexes").resolve("2wikimultihopqa").resolve("index").toAbsolutePath().normalize();
        Path envFile = tempDir.resolve("lightrag.env").toAbsolutePath().normalize();

        String hotpotContent = dense.search("dense env", DatasetCatalog.require("hotpotqa")).get(0).content();
        assertTrue(hotpotContent.contains("INDEX_DIR=" + hotpotIndex), hotpotContent);
        assertTrue(hotpotContent.contains("ENV_FILE=" + envFile), hotpotContent);
        assertTrue(hotpotContent.contains("SOURCE_DIR=" + tempDir.resolve("lightrag-src").toAbsolutePath().normalize()));
        assertTrue(hotpotContent.contains("chunk_top_k=10|max_total_tokens=20000"), hotpotContent);

        String twoWikiContent = dense.search("dense env", DatasetCatalog.require("2wikimultihopqa")).get(0).content();
        assertTrue(twoWikiContent.contains("INDEX_DIR=" + twoWikiIndex), twoWikiContent);
        assertFalse(twoWikiContent.contains("hotpotqa"), twoWikiContent);

        String localContent = light.search("local env", DatasetCatalog.require("musique")).stream()
                .map(Evidence::content)
                .filter(content -> content.contains("ENV|"))
                .findFirst()
                .orElseThrow();
        Path musiqueIndex = tempDir.resolve("indexes").resolve("musique").resolve("index").toAbsolutePath().normalize();
        assertTrue(localContent.contains("INDEX_DIR=" + musiqueIndex), localContent);
        assertTrue(localContent.contains("LLM_MODEL=qa-model"), localContent);
        assertTrue(localContent.contains("LLM_ENV=" + envFile), localContent);
        assertTrue(localContent.contains("top_k=40|chunk_top_k=10|max_total_tokens=30000"), localContent);

        String linearContent = linear.search("linear env", DatasetCatalog.require("hotpotqa")).get(0).content();
        assertTrue(linearContent.contains("ROOT=" + tempDir.resolve("linearroot").toAbsolutePath().normalize()), linearContent);
        assertTrue(linearContent.contains("PYTHON=" + pythonExecutable()), linearContent);
        assertTrue(linearContent.contains("CACHE=" + tempDir.resolve("cache").toAbsolutePath().normalize()), linearContent);
    }

    @Test
    void concurrentRequestsWithDifferentDatasetsDoNotShareEnvironment() throws Exception {
        RagProperties props = propsForFake(fakeScript(), 30_000);
        DenseRetriever dense = new DenseRetriever(props, invoker(4));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Callable<String> hotpot = () -> dense.search("dense env", DatasetCatalog.require("hotpotqa")).get(0).content();
        Callable<String> twoWiki = () ->
                dense.search("dense env", DatasetCatalog.require("2wikimultihopqa")).get(0).content();
        Future<String> f1 = pool.submit(hotpot);
        Future<String> f2 = pool.submit(twoWiki);
        String c1 = f1.get(30, TimeUnit.SECONDS);
        String c2 = f2.get(30, TimeUnit.SECONDS);
        pool.shutdownNow();
        Path hotpotIndex = tempDir.resolve("indexes").resolve("hotpotqa").resolve("index").toAbsolutePath().normalize();
        Path twoWikiIndex = tempDir.resolve("indexes").resolve("2wikimultihopqa").resolve("index").toAbsolutePath().normalize();
        assertTrue(c1.contains("INDEX_DIR=" + hotpotIndex) && !c1.contains("2wikimultihopqa"), c1);
        assertTrue(c2.contains("INDEX_DIR=" + twoWikiIndex) && !c2.contains("hotpotqa/index"), c2);
    }

    @Test
    void errorModesAreClassifiedAndSanitized() throws Exception {
        RagProperties props = propsForFake(fakeScript(), 30_000);
        AgentScopeMcpToolInvoker invoker = invoker(4);
        DenseRetriever dense = new DenseRetriever(props, invoker);
        LightRetriever light = new LightRetriever(props, invoker);
        LinearRetriever linear = new LinearRetriever(props, invoker);
        DatasetCatalog.DatasetEntry hotpotqa = DatasetCatalog.require("hotpotqa");

        RetrievalException status = assertThrows(
                RetrievalException.class, () -> dense.search("status_failure", hotpotqa));
        assertEquals("RETRIEVAL_STATUS_ERROR", status.code());
        assertFalse(status.getMessage().contains("/home/private"), status.getMessage());
        assertTrue(status.getMessage().contains("<path>"), status.getMessage());

        assertEquals("RETRIEVAL_MODE_MISMATCH",
                assertThrows(RetrievalException.class, () -> dense.search("bad_mode", hotpotqa)).code());
        assertEquals("RETRIEVAL_MODE_MISMATCH",
                assertThrows(RetrievalException.class, () -> light.search("bad_mode", hotpotqa)).code());

        assertEquals("RETRIEVAL_INVALID_DATA",
                assertThrows(RetrievalException.class, () -> dense.search("missing_source", hotpotqa)).code());
        assertEquals("RETRIEVAL_INVALID_DATA",
                assertThrows(RetrievalException.class, () -> light.search("missing_source", hotpotqa)).code());
        assertEquals("RETRIEVAL_INVALID_DATA",
                assertThrows(RetrievalException.class, () -> linear.search("missing_source", hotpotqa)).code());

        RetrievalException raised = assertThrows(
                RetrievalException.class, () -> dense.search("raise_error", hotpotqa));
        assertTrue(Set.of("MCP_TOOL_ERROR", "MCP_TRANSPORT_ERROR").contains(raised.code()), raised.code());
        String message = raised.getMessage();
        assertNotNull(message);
        assertFalse(message.contains("C:\\Users"), message);
        assertFalse(message.contains("sk-fake"), message);
        assertFalse(message.contains("Traceback"), message);
    }

    @Test
    void missingConfigurationAndStartFailuresAreReportedSafely() throws Exception {
        RagProperties props = propsForFake(fakeScript(), 5_000);
        AgentScopeMcpToolInvoker invoker = invoker(2);
        DatasetCatalog.DatasetEntry hotpotqa = DatasetCatalog.require("hotpotqa");

        props.getMcp().setPython("");
        RetrievalException missingPython = assertThrows(
                RetrievalException.class, () -> new LinearRetriever(props, invoker).search("q", hotpotqa));
        assertEquals("RETRIEVAL_CONFIG_MISSING", missingPython.code());
        assertTrue(missingPython.getMessage().contains("MCP_PYTHON"));

        props.getMcp().setPython(pythonExecutable());
        props.getMcp().setLightragIndexRoot("");
        RetrievalException missingRoot = assertThrows(
                RetrievalException.class, () -> new DenseRetriever(props, invoker).search("q", hotpotqa));
        assertEquals("RETRIEVAL_CONFIG_MISSING", missingRoot.code());
        assertTrue(missingRoot.getMessage().contains("LIGHTRAG_INDEX_ROOT"));

        McpInvocation badCommand = new McpInvocation(
                "bad-start",
                tempDir.resolve("no-such-python.exe").toString(),
                List.of(fakeScript().toString()),
                Map.of(),
                "search_dense",
                Map.of("query", "q"),
                Duration.ofSeconds(5));
        RetrievalException startFailure = assertThrows(RetrievalException.class, () -> invoker.invoke(badCommand));
        assertEquals("MCP_START_FAILED", startFailure.code());
    }

    @Test
    void pathsWithSpacesWorkForScriptAndIndexDirectories() throws Exception {
        Path spacedDir = Files.createDirectories(tempDir.resolve("dir with spaces"));
        Path spacedScript = spacedDir.resolve("fake mcp server.py");
        Files.copy(fakeScript(), spacedScript);
        Path spacedIndexRoot = Files.createDirectories(tempDir.resolve("index root with spaces"));
        RagProperties props = propsForFake(spacedScript, 30_000);
        props.getMcp().setLightragIndexRoot(spacedIndexRoot.toString());
        AgentScopeMcpToolInvoker invoker = invoker(2);
        DenseRetriever dense = new DenseRetriever(props, invoker);
        LightRetriever light = new LightRetriever(props, invoker);

        String content = dense.search("dense env", DatasetCatalog.require("hotpotqa")).get(0).content();
        Path expectedIndex = spacedIndexRoot.resolve("hotpotqa").resolve("index").toAbsolutePath().normalize();
        assertTrue(content.contains("INDEX_DIR=" + expectedIndex), content);
        assertTrue(content.contains("index root with spaces"), content);

        List<Evidence> local = light.search("local query", DatasetCatalog.require("hotpotqa"));
        assertEquals(3, local.size());
    }

    @Test
    void slowToolTimesOutAndReapsServerAndChildWorker() throws Exception {
        Path serverPidFile = tempDir.resolve("server.pid");
        Path childPidFile = tempDir.resolve("child.pid");
        Map<String, String> env = new LinkedHashMap<>();
        env.put("PYTHONIOENCODING", "utf-8");
        env.put("FAKE_DELAY_SECONDS", "20");
        env.put("FAKE_SPAWN_CHILD", "1");
        env.put("FAKE_CHILD_PID_FILE", childPidFile.toString());
        env.put("FAKE_SERVER_PID_FILE", serverPidFile.toString());
        McpInvocation invocation = new McpInvocation(
                "slow-dense",
                pythonExecutable(),
                List.of(fakeScript().toString()),
                env,
                "search_dense",
                Map.of("query", "slow query", "chunk_top_k", 10, "max_total_tokens", 20000),
                Duration.ofMillis(1500));
        AgentScopeMcpToolInvoker invoker = invoker(2);
        long started = System.nanoTime();
        RetrievalException error = assertThrows(RetrievalException.class, () -> invoker.invoke(invocation));
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        assertEquals("MCP_TIMEOUT", error.code());
        assertTrue(elapsedMs < 10_000, "timeout should return promptly, was " + elapsedMs + "ms");

        Long serverPid = waitForPid(serverPidFile);
        Long childPid = waitForPid(childPidFile);
        assertNotNull(serverPid, "fake server should have written its pid");
        assertNotNull(childPid, "worker child should have written its pid");
        assertTrue(processDeadWithin(serverPid, 3000), "MCP server process must be reaped");
        assertTrue(processDeadWithin(childPid, 3000), "worker child process must be reaped");

        // A normal call still works afterwards (no stale semaphore permits / processes).
        McpInvocation normal = new McpInvocation(
                "normal-dense",
                pythonExecutable(),
                List.of(fakeScript().toString()),
                Map.of("PYTHONIOENCODING", "utf-8"),
                "search_dense",
                Map.of("query", "after timeout"),
                Duration.ofSeconds(30));
        Map<String, Object> payload = invoker.invoke(normal);
        assertEquals("success", payload.get("status"));
    }

    @Test
    void concurrencyLimitSerializesCalls() throws Exception {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("PYTHONIOENCODING", "utf-8");
        env.put("FAKE_DELAY_SECONDS", "0.8");
        AgentScopeMcpToolInvoker single = invoker(1);
        McpInvocation invocation = new McpInvocation(
                "limited",
                pythonExecutable(),
                List.of(fakeScript().toString()),
                env,
                "search_dense",
                Map.of("query", "slow limited"),
                Duration.ofSeconds(20));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        long started = System.nanoTime();
        Future<Map<String, Object>> f1 = pool.submit(() -> single.invoke(invocation));
        Future<Map<String, Object>> f2 = pool.submit(() -> single.invoke(invocation));
        assertEquals("success", f1.get(30, TimeUnit.SECONDS).get("status"));
        assertEquals("success", f2.get(30, TimeUnit.SECONDS).get("status"));
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        pool.shutdownNow();
        assertTrue(elapsedMs >= 1600, "with max-concurrent=1 the two 0.8s calls must serialize, was " + elapsedMs + "ms");
    }

    @Test
    void realCopiedBridgeScriptsHandshakeAndReportMissingIndexesSafely() throws Exception {
        RagProperties props = propsForFake(fakeScript(), 30_000);
        AgentScopeMcpToolInvoker invoker = invoker(2);
        Path scriptsDir = Files.isDirectory(projectRoot().resolve("mcp_servers"))
                ? projectRoot().resolve("mcp_servers")
                : projectRoot().resolve("mcp_servers");
        props.getMcp().setScriptsDir(scriptsDir.toString());
        props.getMcp().getDense().setScript("");
        props.getMcp().getLinear().setScript("");
        props.getMcp().getLight().setScript("");
        props.getMcp().setLightragSourceDir(tempDir.resolve("bad-source").toString());
        Files.createDirectories(tempDir.resolve("bad-source"));

        // Real linearrag.py -> real linearrag_worker.py -> missing index files -> status=error JSON.
        LinearRetriever linear = new LinearRetriever(props, invoker);
        RetrievalException linearError = assertThrows(
                RetrievalException.class, () -> linear.search("q", DatasetCatalog.require("hotpotqa")));
        assertEquals("RETRIEVAL_STATUS_ERROR", linearError.code());
        assertTrue(linearError.getMessage().contains("LinearRAG index files are missing"), linearError.getMessage());
        assertFalse(linearError.getMessage().contains(tempDir.toString()), linearError.getMessage());

        // Real lightrag_dense.py: handshake succeeds, config validation error is returned sanitized.
        DenseRetriever dense = new DenseRetriever(props, invoker);
        RetrievalException denseError = assertThrows(
                RetrievalException.class, () -> dense.search("q", DatasetCatalog.require("hotpotqa")));
        assertTrue(Set.of("MCP_TOOL_ERROR", "MCP_TRANSPORT_ERROR").contains(denseError.code()), denseError.code());
        assertFalse(denseError.getMessage().contains(tempDir.toString()), denseError.getMessage());

        // Real lightrag_local.py: same env validation path.
        LightRetriever light = new LightRetriever(props, invoker);
        RetrievalException lightError = assertThrows(
                RetrievalException.class, () -> light.search("q", DatasetCatalog.require("hotpotqa")));
        assertTrue(Set.of("MCP_TOOL_ERROR", "MCP_TRANSPORT_ERROR").contains(lightError.code()), lightError.code());
        assertFalse(lightError.getMessage().contains(tempDir.toString()), lightError.getMessage());
    }

    private static Long waitForPid(Path pidFile) throws InterruptedException, IOException {
        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline) {
            if (Files.isRegularFile(pidFile)) {
                String text = Files.readString(pidFile, StandardCharsets.UTF_8).trim();
                if (!text.isEmpty()) {
                    return Long.parseLong(text);
                }
            }
            Thread.sleep(50);
        }
        return null;
    }

    private static boolean processDeadWithin(long pid, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (ProcessHandle.of(pid).map(handle -> !handle.isAlive()).orElse(true)) {
                return true;
            }
            Thread.sleep(100);
        }
        return ProcessHandle.of(pid).map(handle -> !handle.isAlive()).orElse(true);
    }
}