package com.agentic.rag.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.agentic.rag.domain.Stage;
import com.agentic.rag.model.LiveAgentRuntime;
import com.agentic.rag.workflow.RagCommand;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LiveReadinessCheckerTest {

    @TempDir
    Path tempDir;

    private RagProperties properties;
    private LiveReadinessChecker checker;

    @BeforeEach
    void setUp() throws IOException {
        properties = new RagProperties();
        RagProperties.Llm llm = properties.getLlm();
        llm.setBaseUrl("http://127.0.0.1:9999/v1");
        llm.setModel("stub-model");
        llm.setApiKey("stub-key");

        Path python = Files.writeString(tempDir.resolve("python.exe"), "fake", StandardCharsets.UTF_8);
        Files.createDirectories(tempDir.resolve("lightrag-src").resolve("lightrag"));
        Files.writeString(
                tempDir.resolve("lightrag-src").resolve("lightrag").resolve("__init__.py"),
                "",
                StandardCharsets.UTF_8);
        Files.writeString(tempDir.resolve("embed.env"), "EMBEDDING_MODEL=x\n", StandardCharsets.UTF_8);
        Path hotpotqaIndex = Files.createDirectories(
                tempDir.resolve("indexes").resolve("hotpotqa").resolve("index"));
        for (String file : List.of(
                "vdb_entities.json", "vdb_chunks.json", "graph_chunk_entity_relation.graphml", "kv_store_text_chunks.json")) {
            Files.writeString(hotpotqaIndex.resolve(file), "{}", StandardCharsets.UTF_8);
        }
        Path nerDir = Files.createDirectories(
                tempDir.resolve("linearroot").resolve("import").resolve("hotpotqa"));
        Files.writeString(nerDir.resolve("ner_results.json"), "{}", StandardCharsets.UTF_8);

        RagProperties.Mcp mcp = properties.getMcp();
        mcp.setScriptsDir(Path.of(System.getProperty("user.dir")).resolve("mcp_servers").toString());
        mcp.setPython(python.toString());
        mcp.setLightragPython(python.toString());
        mcp.setLinearragPython(python.toString());
        mcp.setLightragSourceDir(tempDir.resolve("lightrag-src").toString());
        mcp.setLightragIndexRoot(tempDir.resolve("indexes").toString());
        mcp.setLightragEnvFile(tempDir.resolve("embed.env").toString());
        mcp.setLinearragRoot(tempDir.resolve("linearroot").toString());
        checker = new LiveReadinessChecker(properties, new LiveAgentRuntime(properties));
    }

    private static RagCommand command(String dataset, Stage maxStage, boolean retrieveOnly) {
        return new RagCommand("q", DatasetCatalog.require(dataset), maxStage, retrieveOnly);
    }

    @Test
    void fullyConfiguredHotpotqaIsReady() {
        assertEquals(List.of(), checker.missingItems(command("hotpotqa", Stage.LIGHT, false)));
        assertEquals(List.of(), checker.missingItems(command("hotpotqa", Stage.LINEAR, false)));
        assertEquals(List.of(), checker.missingItems(command("hotpotqa", Stage.DENSE, false)));
        assertEquals(List.of(), checker.missingItems(command("hotpotqa", Stage.LIGHT, true)));
    }

    @Test
    void datasetMappingIsAppliedForBothIndexTypes() {
        List<String> missing = checker.missingItems(command("2wikimultihopqa", Stage.LIGHT, false));
        assertTrue(missing.stream().anyMatch(item -> item.contains("2wikimultihopqa")
                && item.contains("LightRAG 索引")), missing.toString());
        assertTrue(missing.stream().anyMatch(item -> item.contains("import/2wikimultihop/ner_results.json")),
                missing.toString());
        List<String> missingMusique = checker.missingItems(command("musique", Stage.LINEAR, false));
        assertTrue(missingMusique.stream().anyMatch(item -> item.contains("musique/index")), missingMusique.toString());
        assertTrue(missingMusique.stream().anyMatch(item -> item.contains("import/musique/ner_results.json")),
                missingMusique.toString());
    }

    @Test
    void lightLocalIndexFilesAreCheckedOnlyForLightStage() throws IOException {
        Files.delete(tempDir.resolve("indexes").resolve("hotpotqa").resolve("index").resolve("vdb_entities.json"));
        List<String> lightMissing = checker.missingItems(command("hotpotqa", Stage.LIGHT, false));
        assertTrue(lightMissing.stream().anyMatch(item -> item.contains("vdb_entities.json")), lightMissing.toString());
        assertEquals(List.of(), checker.missingItems(command("hotpotqa", Stage.LINEAR, false)));
        assertEquals(List.of(), checker.missingItems(command("hotpotqa", Stage.DENSE, false)));
        assertEquals(List.of(), checker.missingItems(command("hotpotqa", Stage.LIGHT, true)));
    }

    @Test
    void modelConfigIsNotRequiredForRetrieveOnly() {
        properties.getLlm().setBaseUrl("");
        properties.getLlm().setModel("");
        properties.getLlm().setApiKey("");
        checker = new LiveReadinessChecker(properties, new LiveAgentRuntime(properties));
        assertTrue(checker.missingItems(command("hotpotqa", Stage.DENSE, false)).stream()
                .anyMatch(item -> item.contains("LLM_MODEL")));
        assertEquals(List.of(), checker.missingItems(command("hotpotqa", Stage.LIGHT, true)));
    }

    @Test
    void missingLinearAndLightragResourcesAreReportedWithoutAbsolutePaths() throws IOException {
        properties.getMcp().setLinearragRoot("");
        properties.getMcp().setLightragSourceDir(tempDir.resolve("empty-source").toString());
        Files.createDirectories(tempDir.resolve("empty-source"));
        List<String> missing = checker.missingItems(command("hotpotqa", Stage.LIGHT, false));
        assertTrue(missing.stream().anyMatch(item -> item.contains("LINEARRAG_ROOT")), missing.toString());
        assertTrue(missing.stream().anyMatch(item -> item.contains("LIGHTRAG_SOURCE_DIR")), missing.toString());
        assertFalse(missing.stream().anyMatch(item -> item.contains(tempDir.toString())), missing.toString());
    }
}