package com.agentic.rag.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.agentic.rag.support.StubOpenAiServer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Live profile end-to-end offline test: real Spring wiring + real AgentScope ReActAgent model
 * calls (against a local OpenAI-compatible HTTP stub) + real MCP stdio Python tool calls
 * (against the copied fake_mcp_server.py). No network / API key / upstream index is needed.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("live")
class LiveEndToEndIntegrationTest {

    private static final StubOpenAiServer STUB;
    private static final Path FIXTURES;
    private static final String PYTHON;
    private static final Path FAKE_SCRIPT;
    private static final Path PROJECT_ROOT = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();

    static {
        try {
            STUB = new StubOpenAiServer();
            FIXTURES = Files.createTempDirectory("agentic-rag-live-fixtures");
            PYTHON = findPython();
            FAKE_SCRIPT = PROJECT_ROOT.resolve("tests").resolve("fake_mcp_server.py");
            prepareFixtures(FIXTURES);
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static String findPython() {
        String env = System.getenv("MCP_PYTHON");
        if (env != null && !env.isBlank() && Files.isRegularFile(Path.of(env.trim()))) {
            return env.trim();
        }
        for (String candidate : List.of(".venv-mcp/Scripts/python.exe", ".venv-mcp/bin/python")) {
            Path path = PROJECT_ROOT.resolve(candidate);
            if (Files.isRegularFile(path)) {
                return path.toString();
            }
        }
        throw new IllegalStateException("MCP Python environment (.venv-mcp) is required for live E2E tests");
    }

    private static void prepareFixtures(Path root) throws IOException {
        Files.createDirectories(root.resolve("lightrag-src").resolve("lightrag"));
        Files.writeString(root.resolve("lightrag-src").resolve("lightrag").resolve("__init__.py"), "", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("embed.env"), "EMBEDDING_MODEL=fake\n", StandardCharsets.UTF_8);
        Path indexDir = Files.createDirectories(root.resolve("indexes").resolve("hotpotqa").resolve("index"));
        for (String file : List.of(
                "vdb_entities.json", "vdb_chunks.json", "graph_chunk_entity_relation.graphml", "kv_store_text_chunks.json")) {
            Files.writeString(indexDir.resolve(file), "{}", StandardCharsets.UTF_8);
        }
        Path importDir = Files.createDirectories(root.resolve("linearroot").resolve("import").resolve("hotpotqa"));
        Files.writeString(importDir.resolve("ner_results.json"), "{}", StandardCharsets.UTF_8);
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("rag.llm.base-url", STUB::baseUrl);
        registry.add("rag.llm.model", () -> "stub-model");
        registry.add("rag.llm.api-key", () -> "stub-key");
        registry.add("rag.llm.timeout-ms", () -> "5000");
        registry.add("rag.llm.node-wait-ms", () -> "8000");
        registry.add("rag.mcp.python", () -> PYTHON);
        registry.add("rag.mcp.lightrag-python", () -> PYTHON);
        registry.add("rag.mcp.linearrag-python", () -> PYTHON);
        registry.add("rag.mcp.lightrag-source-dir", () -> FIXTURES.resolve("lightrag-src").toString());
        registry.add("rag.mcp.lightrag-index-root", () -> FIXTURES.resolve("indexes").toString());
        registry.add("rag.mcp.lightrag-env-file", () -> FIXTURES.resolve("embed.env").toString());
        registry.add("rag.mcp.linearrag-root", () -> FIXTURES.resolve("linearroot").toString());
        registry.add("rag.mcp.linearrag-cache-dir", () -> FIXTURES.resolve("cache").toString());
        registry.add("rag.mcp.dense.script", FAKE_SCRIPT::toString);
        registry.add("rag.mcp.linear.script", FAKE_SCRIPT::toString);
        registry.add("rag.mcp.light.script", FAKE_SCRIPT::toString);
    }

    @Autowired
    private MockMvc mockMvc;

    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void resetStub() {
        STUB.reset();
    }

    @Test
    void liveRequestRunsRealAgentScopeAgentsAndRealMcpStdio() throws Exception {
        String bodyJson = "{\"query\":\"live e2e question\",\"dataset\":\"hotpotqa\",\"maxStage\":\"light\",\"retrieveOnly\":false}";
        MvcResult result = mockMvc.perform(post("/api/rag/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content(bodyJson))
                .andReturn();
        assertEquals(200, result.getResponse().getStatus());
        JsonNode body = mapper.readTree(result.getResponse().getContentAsByteArray());
        assertEquals("live", body.path("mode").asText());
        assertEquals("answered", body.path("status").asText());
        assertEquals("dense", body.path("currentStage").asText());
        assertEquals("这是来自模型的中文回答。[1]", body.path("answer").asText());
        assertEquals(List.of("chunk-001"),
                mapper.convertValue(body.path("answerSourceIds"), List.class));
        JsonNode sources = body.path("sources");
        assertEquals(1, sources.size());
        assertEquals("chunk-001", sources.get(0).path("sourceId").asText());
        assertEquals("hotpotqa/doc-001", sources.get(0).path("sourceRef").asText());
        assertEquals("dense", sources.get(0).path("stage").asText());

        List<String> retrieveStages = new java.util.ArrayList<>();
        int judgeCount = 0;
        int answerEvents = 0;
        for (JsonNode event : body.path("stageHistory")) {
            String node = event.path("node").asText();
            if ("retrieve".equals(node)) {
                retrieveStages.add(event.path("stage").asText());
            } else if ("judge".equals(node)) {
                judgeCount++;
                assertTrue(event.path("sufficient").asBoolean());
                assertEquals("两条证据形成完整关联", event.path("reason").asText());
            } else if ("answer".equals(node)) {
                answerEvents++;
            }
        }
        assertEquals(List.of("dense"), retrieveStages);
        assertEquals(1, judgeCount);
        assertEquals(1, answerEvents);

        // Both model calls really went through AgentScope ReActAgent roles.
        List<StubOpenAiServer.Recorded> requests = STUB.requests();
        assertEquals(2, requests.size());
        StubOpenAiServer.Recorded judge = requests.get(0);
        assertEquals("/v1/chat/completions", judge.path());
        assertEquals("Bearer stub-key", judge.authorization());
        assertTrue(judge.systemPrompt().contains("证据充分性判定器"));
        assertTrue(judge.userPrompt().contains("live e2e question"));
        assertTrue(judge.userPrompt().contains("[1] chunk_id=chunk-001 source=hotpotqa/doc-001"));
        assertTrue(judge.body().has("response_format"));
        assertEquals(350, judge.body().path("max_tokens").asInt());
        assertEquals(2, judge.body().path("messages").size());

        StubOpenAiServer.Recorded answer = requests.get(1);
        assertTrue(answer.systemPrompt().contains("基于检索证据的问答助手"));
        assertFalse(answer.body().has("response_format"));
        assertEquals(600, answer.body().path("max_tokens").asInt());
        assertEquals(2, answer.body().path("messages").size());
        assertTrue(answer.userPrompt().contains("[1] chunk_id=chunk-001 source=hotpotqa/doc-001"));
    }

    @Test
    void liveInsufficientJudgeDoesNotCallAnswerModel() throws Exception {
        STUB.setResponder(request -> {
            if (request.systemPrompt().contains("证据充分性判定器")) {
                return StubOpenAiServer.Reply.ok(
                        StubOpenAiServer.judgeJson(false, "缺少关键年份", List.of("出生年份"), List.of()));
            }
            return StubOpenAiServer.Reply.ok("不应被调用。[1]");
        });
        String bodyJson = "{\"query\":\"live insufficient\",\"dataset\":\"hotpotqa\",\"maxStage\":\"dense\"}";
        MvcResult result = mockMvc.perform(post("/api/rag/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content(bodyJson))
                .andReturn();
        assertEquals(200, result.getResponse().getStatus());
        JsonNode body = mapper.readTree(result.getResponse().getContentAsByteArray());
        assertEquals("insufficient", body.path("status").asText());
        assertTrue(body.path("answer").asText().contains("缺少：出生年份"));
        assertEquals(1, STUB.callCount(), "only the Judge role may call the model when insufficient");
        assertTrue(STUB.requests().get(0).systemPrompt().contains("证据充分性判定器"));
    }

    @Test
    void liveRetrieveOnlyUsesRealMcpWithoutModelCalls() throws Exception {
        String bodyJson = "{\"query\":\"live retrieve only\",\"dataset\":\"hotpotqa\",\"maxStage\":\"light\",\"retrieveOnly\":true}";
        MvcResult result = mockMvc.perform(post("/api/rag/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content(bodyJson))
                .andReturn();
        assertEquals(200, result.getResponse().getStatus());
        JsonNode body = mapper.readTree(result.getResponse().getContentAsByteArray());
        assertEquals("retrieved", body.path("status").asText());
        assertEquals("dense", body.path("currentStage").asText());
        assertEquals(1, body.path("sources").size());
        assertEquals("chunk-001", body.path("sources").get(0).path("sourceId").asText());
        assertEquals(0, STUB.callCount());
    }
}