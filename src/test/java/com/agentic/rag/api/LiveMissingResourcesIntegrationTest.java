package com.agentic.rag.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Live mode must report concrete missing items and never silently fall back to demo data. */
@SpringBootTest(properties = {
    "rag.llm.base-url=",
    "rag.llm.model=",
    "rag.llm.api-key=",
    "rag.mcp.python=",
    "rag.mcp.lightrag-python=",
    "rag.mcp.linearrag-python=",
    "rag.mcp.lightrag-source-dir=",
    "rag.mcp.lightrag-index-root=",
    "rag.mcp.lightrag-env-file=",
    "rag.mcp.linearrag-root=",
    "rag.mcp.dense.script=",
    "rag.mcp.linear.script=",
    "rag.mcp.light.script="
})
@AutoConfigureMockMvc
@ActiveProfiles("live")
class LiveMissingResourcesIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode askMissing(String json) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/rag/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content(json))
                .andReturn();
        assertEquals(502, result.getResponse().getStatus());
        return mapper.readTree(result.getResponse().getContentAsByteArray());
    }

    private static List<String> missingOf(JsonNode body) {
        List<String> items = new ArrayList<>();
        for (JsonNode item : body.path("missingInfo")) {
            items.add(item.asText());
        }
        return items;
    }

    @Test
    void liveRequestMissingResourcesReturns502WithSpecificItems() throws Exception {
        JsonNode body = askMissing("{\"query\":\"hello\",\"dataset\":\"hotpotqa\",\"maxStage\":\"light\"}");
        assertEquals("error", body.path("status").asText());
        assertEquals("live", body.path("mode").asText());
        assertEquals("DEPENDENCY_NOT_CONFIGURED", body.path("errorCode").asText());
        assertNotNull(body.path("requestId").asText());
        assertTrue(body.path("answer").isNull());
        assertEquals(0, body.path("stageHistory").size());
        assertTrue(body.path("errorMessage").asText().contains("live 模式缺少配置或资源"));
        List<String> missing = missingOf(body);
        assertTrue(missing.stream().anyMatch(item -> item.contains("LLM_BASE_URL")), missing.toString());
        assertTrue(missing.stream().anyMatch(item -> item.contains("LLM_MODEL")), missing.toString());
        assertTrue(missing.stream().anyMatch(item -> item.contains("LLM_API_KEY")), missing.toString());
        assertTrue(missing.stream().anyMatch(item -> item.contains("LIGHTRAG_PYTHON")), missing.toString());
        assertTrue(missing.stream().anyMatch(item -> item.contains("LIGHTRAG_INDEX_ROOT")), missing.toString());
        assertTrue(missing.stream().anyMatch(item -> item.contains("LIGHTRAG_ENV_FILE")), missing.toString());
        assertTrue(missing.stream().anyMatch(item -> item.contains("MCP_PYTHON")), missing.toString());
        assertTrue(missing.stream().anyMatch(item -> item.contains("LINEARRAG_ROOT")), missing.toString());
        assertFalse(missing.stream().anyMatch(item -> item.contains("MCP 脚本缺失：linearrag_worker.py")));
    }

    @Test
    void stageLimitsChangeWhichResourcesAreReported() throws Exception {
        JsonNode denseOnly = askMissing("{\"query\":\"hello\",\"dataset\":\"hotpotqa\",\"maxStage\":\"dense\"}");
        List<String> denseMissing = missingOf(denseOnly);
        assertTrue(denseMissing.stream().anyMatch(item -> item.contains("LLM_MODEL")));
        assertTrue(denseMissing.stream().anyMatch(item -> item.contains("LIGHTRAG_INDEX_ROOT")));
        assertFalse(denseMissing.stream().anyMatch(item -> item.contains("LINEARRAG_ROOT")));
        assertFalse(denseMissing.stream().anyMatch(item -> item.contains("MCP_PYTHON")));

        JsonNode retrieveOnly = askMissing(
                "{\"query\":\"hello\",\"dataset\":\"hotpotqa\",\"maxStage\":\"light\",\"retrieveOnly\":true}");
        List<String> retrieveMissing = missingOf(retrieveOnly);
        assertTrue(retrieveMissing.stream().anyMatch(item -> item.contains("LIGHTRAG_PYTHON")));
        assertFalse(retrieveMissing.stream().anyMatch(item -> item.contains("LLM_MODEL")),
                "retrieveOnly must not require the Judge/Answer model: " + retrieveMissing);
        assertFalse(retrieveMissing.stream().anyMatch(item -> item.contains("LLM_API_KEY")));
        assertFalse(retrieveMissing.stream().anyMatch(item -> item.contains("LINEARRAG_ROOT")));
    }
}