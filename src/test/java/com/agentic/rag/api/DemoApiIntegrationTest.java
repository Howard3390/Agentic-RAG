package com.agentic.rag.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("demo")
class DemoApiIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    private final ObjectMapper mapper = new ObjectMapper();

    private record ApiCall(int status, JsonNode body) {
        List<String> retrieveStages() {
            List<String> stages = new ArrayList<>();
            for (JsonNode event : body.path("stageHistory")) {
                if ("retrieve".equals(event.path("node").asText())) {
                    stages.add(event.path("stage").asText());
                }
            }
            return stages;
        }

        List<SyntheticEvent> events(String node) {
            List<SyntheticEvent> list = new ArrayList<>();
            for (JsonNode event : body.path("stageHistory")) {
                if (node.equals(event.path("node").asText())) {
                    list.add(new SyntheticEvent(event));
                }
            }
            return list;
        }
    }

    private record SyntheticEvent(JsonNode node) {
        String stage() {
            return node.path("stage").asText();
        }

        String errorCode() {
            return node.has("errorCode") ? node.get("errorCode").asText() : null;
        }

        boolean skipped() {
            return node.path("skipped").asBoolean(false);
        }

        Integer keptCount() {
            return node.has("keptCount") ? node.get("keptCount").asInt() : null;
        }

        Integer evidenceCount() {
            return node.has("evidenceCount") ? node.get("evidenceCount").asInt() : null;
        }

        Boolean sufficient() {
            return node.has("sufficient") ? node.get("sufficient").asBoolean() : null;
        }
    }

    private ApiCall ask(String query, String dataset, String maxStage, Boolean retrieveOnly) throws Exception {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("query", query);
        if (dataset != null) {
            payload.put("dataset", dataset);
        }
        if (maxStage != null) {
            payload.put("maxStage", maxStage);
        }
        if (retrieveOnly != null) {
            payload.put("retrieveOnly", retrieveOnly);
        }
        return rawAsk(mapper.writeValueAsString(payload));
    }

    private ApiCall rawAsk(String json) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/rag/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content(json))
                .andReturn();
        int status = result.getResponse().getStatus();
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        return new ApiCall(status, content.isEmpty() ? mapper.nullNode() : mapper.readTree(content));
    }

    @Test
    void crossDocumentDemoIsSufficientOnlyAtThirdStage() throws Exception {
        ApiCall call = ask("演示跨文档问题", "hotpotqa", "light", null);
        assertEquals(200, call.status());
        JsonNode body = call.body();
        assertEquals("demo", body.path("mode").asText());
        assertEquals("answered", body.path("status").asText());
        assertEquals("light", body.path("currentStage").asText());
        assertTrue(body.path("requestId").asText().length() > 10);
        assertTrue(body.path("elapsedMs").asLong() >= 0);
        assertTrue(body.path("retrieveOnly").isBoolean());
        assertFalse(body.path("retrieveOnly").asBoolean());
        assertEquals("hotpotqa", body.path("dataset").asText());
        assertEquals("light", body.path("maxStage").asText());

        assertEquals(List.of("dense", "linear", "light"), call.retrieveStages());
        List<SyntheticEvent> judges = call.events("judge");
        assertEquals(3, judges.size());
        assertEquals(List.of(false, false, true), judges.stream().map(SyntheticEvent::sufficient).toList());
        assertEquals(2, call.events("compress").size());
        assertEquals(1, call.events("compress").get(0).keptCount());
        assertEquals(1, call.events("compress").get(1).keptCount());
        assertEquals(1, call.events("answer").size());

        String answer = body.path("answer").asText();
        assertTrue(answer.contains("[1][2]"));
        assertEquals(List.of("demo-g1", "demo-l1"),
                mapper.convertValue(body.path("answerSourceIds"), List.class));
        JsonNode sources = body.path("sources");
        assertEquals(2, sources.size());
        assertEquals(1, sources.get(0).path("number").asInt());
        assertEquals("demo-g1", sources.get(0).path("sourceId").asText());
        assertTrue(sources.get(0).path("sourceRef").asText().startsWith("hotpotqa/demo/"));
        assertEquals("light", sources.get(0).path("stage").asText());
        assertTrue(sources.get(0).path("excerpt").asText().contains("模拟数据"));
        assertEquals(2, sources.get(1).path("number").asInt());
        assertEquals("demo-l1", sources.get(1).path("sourceId").asText());
        assertEquals("linear", sources.get(1).path("stage").asText());
        assertTrue(body.path("missingInfo").isArray());
        assertEquals(0, body.path("missingInfo").size());
    }

    @Test
    void firstStageDemoStopsAfterDense() throws Exception {
        ApiCall call = ask("演示第一阶段问题", "hotpotqa", "light", false);
        assertEquals(200, call.status());
        assertEquals("answered", call.body().path("status").asText());
        assertEquals("dense", call.body().path("currentStage").asText());
        assertEquals(List.of("dense"), call.retrieveStages());
        assertEquals(1, call.events("answer").size());
        assertEquals(List.of("demo-stage1-d1"),
                mapper.convertValue(call.body().path("answerSourceIds"), List.class));
        assertTrue(call.body().path("answer").asText().contains("[1]"));
        assertEquals(1, call.body().path("sources").size());
    }

    @Test
    void secondStageDemoStopsAfterLinear() throws Exception {
        ApiCall call = ask("演示第二阶段问题", "2wikimultihopqa", "light", false);
        assertEquals(200, call.status());
        assertEquals("answered", call.body().path("status").asText());
        assertEquals("linear", call.body().path("currentStage").asText());
        assertEquals(List.of("dense", "linear"), call.retrieveStages());
        assertEquals("2wikimultihopqa", call.body().path("dataset").asText());
        assertEquals(1, call.events("answer").size());
        assertEquals(List.of("demo-stage2-l1"),
                mapper.convertValue(call.body().path("answerSourceIds"), List.class));
        assertTrue(call.body().path("answer").asText().contains("贝多芬"));
        assertTrue(call.body().path("sources").get(0).path("sourceRef").asText()
                .startsWith("2wikimultihopqa/demo/"));
    }

    @Test
    void allInsufficientDemoRefusesWithoutAnswerCall() throws Exception {
        ApiCall call = ask("演示证据不足问题", "hotpotqa", null, null);
        assertEquals(200, call.status());
        assertEquals("insufficient", call.body().path("status").asText());
        assertEquals("light", call.body().path("currentStage").asText());
        assertEquals(List.of("dense", "linear", "light"), call.retrieveStages());
        assertTrue(call.events("answer").isEmpty());
        assertTrue(call.body().path("answer").asText().contains("证据不足"));
        assertTrue(call.body().path("answer").asText().contains("缺少：关键事实证据"));
        assertEquals(0, call.body().path("answerSourceIds").size());
        assertEquals(0, call.body().path("sources").size());
        assertEquals(List.of("关键事实证据"), mapper.convertValue(call.body().path("missingInfo"), List.class));
        assertEquals(3, call.events("judge").size());
    }

    @Test
    void maxStageLimitsDemoCascade() throws Exception {
        ApiCall call = ask("演示跨文档问题", "hotpotqa", "linear", false);
        assertEquals(200, call.status());
        assertEquals("insufficient", call.body().path("status").asText());
        assertEquals("linear", call.body().path("currentStage").asText());
        assertEquals(List.of("dense", "linear"), call.retrieveStages());
        assertTrue(call.events("answer").isEmpty());
        assertTrue(call.body().path("answer").asText().contains("缺少：授勋名单与出生年份之间的直接关联证据"));
        assertEquals(List.of("授勋名单与出生年份之间的直接关联证据"),
                mapper.convertValue(call.body().path("missingInfo"), List.class));
    }

    @Test
    void retrieveOnlyReturnsDenseEvidenceOnly() throws Exception {
        ApiCall call = ask("演示跨文档问题", "hotpotqa", "light", true);
        assertEquals(200, call.status());
        assertEquals("retrieved", call.body().path("status").asText());
        assertEquals("dense", call.body().path("currentStage").asText());
        assertEquals(List.of("dense"), call.retrieveStages());
        assertTrue(call.events("judge").isEmpty());
        assertTrue(call.events("answer").isEmpty());
        assertEquals(1, call.body().path("sources").size());
        assertEquals("demo-d1", call.body().path("sources").get(0).path("sourceId").asText());
        assertTrue(call.body().path("answer").isNull());
        assertTrue(call.body().path("answerSourceIds").isEmpty());
    }

    @Test
    void dependencyFailureDemoReturns502WithFailedStageAndTrace() throws Exception {
        ApiCall call = ask("演示依赖故障问题", "hotpotqa", "light", false);
        assertEquals(502, call.status());
        JsonNode body = call.body();
        assertEquals("error", body.path("status").asText());
        assertEquals("DEPENDENCY_FAILURE", body.path("errorCode").asText());
        assertEquals("light", body.path("failedStage").asText());
        assertTrue(body.path("requestId").asText().length() > 10);
        assertTrue(body.path("answer").isNull());
        assertTrue(body.path("stageHistory").size() >= 6);
        assertEquals("DEMO_DENSE_FAILURE", call.events("retrieve").get(0).errorCode());
        assertEquals("JUDGE_INVALID_JSON", call.events("judge").get(1).errorCode());
        assertTrue(call.events("judge").get(0).skipped());
        assertTrue(call.events("judge").get(2).skipped());
        assertEquals("DEMO_LIGHT_FAILURE", call.events("retrieve").get(2).errorCode());
    }

    @Test
    void invalidCitationDemoReturnsControlled502() throws Exception {
        ApiCall call = ask("演示引用错误问题", "hotpotqa", "light", false);
        assertEquals(502, call.status());
        JsonNode body = call.body();
        assertEquals("error", body.path("status").asText());
        assertEquals("ANSWER_CITATION_ZERO", body.path("errorCode").asText());
        assertTrue(body.path("answer").isNull());
        assertTrue(body.path("errorMessage").asText().contains("引用校验"));
        List<SyntheticEvent> answers = call.events("answer");
        assertEquals(1, answers.size());
        assertEquals("ANSWER_CITATION_ZERO", answers.get(0).errorCode());
    }

    @Test
    void invalidRequestsReturn400() throws Exception {
        assertEquals(400, rawAsk("{\"query\":\"   \"}").status());
        assertEquals("INVALID_REQUEST", rawAsk("{\"query\":\"   \"}").body().path("errorCode").asText());
        assertEquals(400, rawAsk("{}").status());
        assertEquals(400, rawAsk("{bad json").status());
        assertEquals("INVALID_REQUEST", rawAsk("{bad json").body().path("errorCode").asText());
        ApiCall badDataset = rawAsk("{\"query\":\"ok\",\"dataset\":\"unknown\"}");
        assertEquals(400, badDataset.status());
        assertTrue(badDataset.body().path("errorMessage").asText().contains("dataset"));
        ApiCall badStage = rawAsk("{\"query\":\"ok\",\"maxStage\":\"deep\"}");
        assertEquals(400, badStage.status());
        assertTrue(badStage.body().path("errorMessage").asText().contains("maxStage"));
        ApiCall badType = rawAsk("{\"query\":\"ok\",\"retrieveOnly\":\"maybe\"}");
        assertEquals(400, badType.status());
    }

    @Test
    void repeatedRequestsDoNotLeakState() throws Exception {
        ApiCall first = ask("演示跨文档问题", "hotpotqa", "light", false);
        ApiCall second = ask("演示第一阶段问题", "hotpotqa", "light", false);
        assertTrue(!first.body().path("requestId").asText().equals(second.body().path("requestId").asText()));
        assertEquals(List.of("dense"), second.retrieveStages());
        assertEquals("answered", second.body().path("status").asText());
        assertEquals(1, second.body().path("sources").size());
        ApiCall third = ask("演示证据不足问题", "musique", "light", false);
        assertEquals("insufficient", third.body().path("status").asText());
        assertEquals(0, third.body().path("sources").size());
    }

    @Test
    void pageServesChineseUiWithRequiredControls() throws Exception {
        // "/" is the Spring Boot welcome page forward; MockMvc does not follow forwards, so
        // content is verified on the static resource itself (a real server serves the same file).
        MvcResult root = mockMvc.perform(get("/")).andReturn();
        assertEquals(200, root.getResponse().getStatus());
        MvcResult result = mockMvc.perform(get("/index.html")).andReturn();
        assertEquals(200, result.getResponse().getStatus());
        String html = new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertTrue(html.contains("Agentic RAG 三阶段问答台"));
        assertTrue(html.contains("id=\"query\""));
        assertTrue(html.contains("id=\"dataset\""));
        assertTrue(html.contains("id=\"maxStage\""));
        assertTrue(html.contains("id=\"retrieveOnly\""));
        assertTrue(html.contains("app.js"));
        assertTrue(html.contains("模拟数据（demo）"));
        assertNotNull(html);

        MvcResult script = mockMvc.perform(get("/app.js")).andReturn();
        assertEquals(200, script.getResponse().getStatus());
        String js = new String(script.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertTrue(js.contains("textContent"));
        assertFalse(js.contains("innerHTML"));
        assertTrue(js.contains("requestSeq"));
    }

    @Test
    void missingStaticResourceReturns404InsteadOf500() throws Exception {
        MvcResult missing = mockMvc.perform(get("/does-not-exist.txt")).andReturn();
        assertEquals(404, missing.getResponse().getStatus());
        JsonNode body = mapper.readTree(missing.getResponse().getContentAsByteArray());
        assertEquals("NOT_FOUND", body.path("errorCode").asText());
    }
}