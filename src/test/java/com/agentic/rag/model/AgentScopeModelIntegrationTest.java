package com.agentic.rag.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.agentic.rag.config.RagProperties;
import com.agentic.rag.domain.Evidence;
import com.agentic.rag.domain.JudgeDecision;
import com.agentic.rag.domain.Stage;
import com.agentic.rag.support.StubOpenAiServer;
import com.agentic.rag.support.TestSupport;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Offline tests that exercise the real AgentScope Java 2.0.1 call path (ReActAgent +
 * OpenAIChatModel) against a local HTTP stub of the OpenAI-compatible endpoint.
 */
class AgentScopeModelIntegrationTest {

    private static RagProperties properties(StubOpenAiServer stub) {
        RagProperties properties = new RagProperties();
        RagProperties.Llm llm = properties.getLlm();
        llm.setBaseUrl(stub.baseUrl());
        llm.setModel("stub-model");
        llm.setApiKey("stub-key");
        llm.setTemperature(0.0);
        llm.setJudgeMaxTokens(350);
        llm.setAnswerMaxTokens(600);
        llm.setTimeoutMs(5000);
        llm.setMaxAttempts(2);
        llm.setRetryBackoffMs(30);
        llm.setNodeWaitMs(8000);
        llm.setMaxIters(1);
        llm.setNativeStructuredOutput(true);
        llm.setEnableThinking(false);
        return properties;
    }

    @Test
    void judgeAndAnswerExecuteThroughAgentScopeWithExpectedRequestContract() throws Exception {
        try (StubOpenAiServer stub = new StubOpenAiServer()) {
            RagProperties properties = properties(stub);
            LiveAgentRuntime runtime = new LiveAgentRuntime(properties);
            assertTrue(runtime.available());
            EvidenceJudge judge = new EvidenceJudge(runtime::judge);
            GroundedAnswerService answerService = new GroundedAnswerService(runtime::answer);

            Evidence first = TestSupport.evidence("dense:a", "alpha text", "chunk-a", "doc-a", Stage.DENSE);
            Evidence second = TestSupport.evidence("linear:b", "beta text", "chunk-b", "doc-b", Stage.LINEAR);
            JudgeDecision decision = judge.judge("测试问题", List.of(first, second));
            assertTrue(decision.sufficient());
            assertEquals("两条证据形成完整关联", decision.reason());
            assertEquals(List.of(1), decision.supportingIds());

            GroundedAnswerService.AnswerResult answer = answerService.answer("测试问题", List.of(first));
            assertEquals("这是来自模型的中文回答。[1]", answer.answer());
            assertEquals(List.of("chunk-a"), answer.sourceIds());

            List<StubOpenAiServer.Recorded> requests = stub.requests();
            assertEquals(2, requests.size());

            StubOpenAiServer.Recorded judgeRequest = requests.get(0);
            assertEquals("/v1/chat/completions", judgeRequest.path());
            assertEquals("Bearer stub-key", judgeRequest.authorization());
            assertEquals("stub-model", judgeRequest.body().path("model").asText());
            assertEquals(0.0, judgeRequest.body().path("temperature").asDouble(), 0.0001);
            assertEquals(350, judgeRequest.body().path("max_tokens").asInt());
            assertFalse(judgeRequest.body().path("enable_thinking").asBoolean(true));
            assertFalse(judgeRequest.body().path("stream").asBoolean(true));
            assertEquals(2, judgeRequest.body().path("messages").size());
            assertEquals("system", judgeRequest.body().path("messages").get(0).path("role").asText());
            assertTrue(judgeRequest.systemPrompt().contains("证据充分性判定器"));
            assertEquals("user", judgeRequest.body().path("messages").get(1).path("role").asText());
            assertTrue(judgeRequest.userPrompt().startsWith("问题：测试问题\n\n证据：\n"));
            assertTrue(judgeRequest.userPrompt().contains("[1] chunk_id=chunk-a source=doc-a\n"));
            assertTrue(judgeRequest.userPrompt().contains("[2] chunk_id=chunk-b source=doc-b\n"));
            assertTrue(judgeRequest.body().has("response_format"), "Judge must use AgentScope structured output");
            String format = judgeRequest.body().path("response_format").toString();
            assertTrue(format.contains("json_schema") || format.contains("supporting_ids"), format);
            assertTrue(format.contains("generate_response") || judgeRequest.body().has("tools"), format);

            StubOpenAiServer.Recorded answerRequest = requests.get(1);
            assertEquals("stub-model", answerRequest.body().path("model").asText());
            assertEquals(600, answerRequest.body().path("max_tokens").asInt());
            assertEquals(0.0, answerRequest.body().path("temperature").asDouble(), 0.0001);
            assertFalse(answerRequest.body().path("enable_thinking").asBoolean(true));
            assertEquals(2, answerRequest.body().path("messages").size());
            assertTrue(answerRequest.systemPrompt().contains("基于检索证据的问答助手"));
            assertTrue(answerRequest.userPrompt().startsWith("问题：测试问题\n\n证据：\n"));
            assertTrue(answerRequest.userPrompt().contains("[1] chunk_id=chunk-a source=doc-a\n"));
            assertFalse(answerRequest.userPrompt().contains("chunk-b"));
            assertFalse(answerRequest.body().has("response_format"));
            assertFalse(answerRequest.body().has("tools"));

            // A second call must not carry any memory from the first call (independent context).
            Evidence third = TestSupport.evidence("dense:c", "gamma text", "chunk-c", "doc-c", Stage.DENSE);
            judge.judge("第二问", List.of(third));
            List<StubOpenAiServer.Recorded> after = stub.requests();
            assertEquals(3, after.size());
            StubOpenAiServer.Recorded secondJudge = after.get(2);
            assertEquals(2, secondJudge.body().path("messages").size());
            assertTrue(secondJudge.userPrompt().contains("第二问"));
            assertTrue(secondJudge.userPrompt().contains("[1] chunk_id=chunk-c source=doc-c\n"));
            assertFalse(secondJudge.userPrompt().contains("chunk-a"));
        }
    }

    @Test
    void transientHttpErrorsAreRetriedOnceOnly() throws Exception {
        try (StubOpenAiServer stub = new StubOpenAiServer()) {
            RagProperties properties = properties(stub);
            LiveAgentRuntime runtime = new LiveAgentRuntime(properties);
            GroundedAnswerService answerService = new GroundedAnswerService(runtime::answer);

            // 500 then 200 => retried exactly once and succeeds.
            AtomicInteger calls = new AtomicInteger();
            stub.setResponder(request -> {
                if (calls.incrementAndGet() == 1) {
                    return StubOpenAiServer.Reply.error(500, "temporary outage");
                }
                return StubOpenAiServer.Reply.ok("重试成功。[1]");
            });
            Evidence evidence = TestSupport.evidence("dense:a", "alpha", "chunk-a", "doc-a", Stage.DENSE);
            GroundedAnswerService.AnswerResult result = answerService.answer("q", List.of(evidence));
            assertEquals("重试成功。[1]", result.answer());
            assertEquals(2, stub.callCount());

            // 429 then 200 => retryable as well.
            stub.setResponder(new java.util.function.Function<>() {
                private int n;

                @Override
                public StubOpenAiServer.Reply apply(StubOpenAiServer.Recorded request) {
                    if (++n == 1) {
                        return StubOpenAiServer.Reply.error(429, "rate limited");
                    }
                    return StubOpenAiServer.Reply.ok("限流重试成功。[1]");
                }
            });
            int before = stub.callCount();
            assertEquals("限流重试成功。[1]", answerService.answer("q", List.of(evidence)).answer());
            assertEquals(before + 2, stub.callCount());

            // 400 is not retried.
            stub.setResponder(request -> StubOpenAiServer.Reply.error(400, "bad request"));
            int beforeBad = stub.callCount();
            AnswerException bad = assertThrows(
                    AnswerException.class, () -> answerService.answer("q", List.of(evidence)));
            assertEquals("ANSWER_CALL_FAILED", bad.code());
            assertEquals(beforeBad + 1, stub.callCount());

            // Judge structured call: 500 then 200 also retries once and succeeds.
            AtomicInteger judgeCalls = new AtomicInteger();
            stub.setResponder(request -> {
                if (judgeCalls.incrementAndGet() == 1) {
                    return StubOpenAiServer.Reply.error(503, "temporary unavailable");
                }
                return StubOpenAiServer.Reply.ok(
                        StubOpenAiServer.judgeJson(true, "重试后充分", List.of(), List.of(1)));
            });
            int beforeJudge = stub.callCount();
            EvidenceJudge judge = new EvidenceJudge(runtime::judge);
            JudgeDecision decision = judge.judge("q", List.of(evidence));
            assertTrue(decision.sufficient());
            assertEquals(beforeJudge + 2, stub.callCount());
        }
    }

    @Test
    void maxAttemptsOneDisablesRetry() throws Exception {
        try (StubOpenAiServer stub = new StubOpenAiServer()) {
            RagProperties properties = properties(stub);
            properties.getLlm().setMaxAttempts(1);
            LiveAgentRuntime runtime = new LiveAgentRuntime(properties);
            GroundedAnswerService answerService = new GroundedAnswerService(runtime::answer);
            stub.setResponder(request -> StubOpenAiServer.Reply.error(500, "outage"));
            Evidence evidence = TestSupport.evidence("dense:a", "alpha", "chunk-a", "doc-a", Stage.DENSE);
            AnswerException error = assertThrows(
                    AnswerException.class, () -> answerService.answer("q", List.of(evidence)));
            assertEquals("ANSWER_CALL_FAILED", error.code());
            assertEquals(1, stub.callCount());
        }
    }

    @Test
    void timeoutsAreEnforcedAndMappedToControlledErrors() throws Exception {
        try (StubOpenAiServer stub = new StubOpenAiServer()) {
            RagProperties properties = properties(stub);
            RagProperties.Llm llm = properties.getLlm();
            llm.setTimeoutMs(300);
            llm.setMaxAttempts(2);
            llm.setRetryBackoffMs(20);
            llm.setNodeWaitMs(1000);
            stub.setResponder(request -> StubOpenAiServer.Reply.ok("迟到的回答。[1]").withDelay(2500));
            LiveAgentRuntime runtime = new LiveAgentRuntime(properties);
            GroundedAnswerService answerService = new GroundedAnswerService(runtime::answer);
            Evidence evidence = TestSupport.evidence("dense:a", "alpha", "chunk-a", "doc-a", Stage.DENSE);

            long started = System.nanoTime();
            AnswerException error = assertThrows(
                    AnswerException.class, () -> answerService.answer("q", List.of(evidence)));
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            assertEquals("ANSWER_TIMEOUT", error.code());
            assertTrue(elapsedMs < 3000, "timeout should return promptly, was " + elapsedMs + "ms");
            assertTrue(stub.callCount() >= 2, "first attempt times out and is retried once");

            EvidenceJudge judge = new EvidenceJudge(runtime::judge);
            JudgeException judgeError = assertThrows(JudgeException.class, () -> judge.judge("q", List.of(evidence)));
            assertTrue(List.of("JUDGE_TIMEOUT", "JUDGE_INVALID_JSON").contains(judgeError.code()), judgeError.code());
            if ("JUDGE_TIMEOUT".equals(judgeError.code())) {
                assertTrue(judgeError.getMessage().contains("超时"));
            }
        }
    }

    @Test
    void missingModelConfigurationIsReportedWithoutHttpCalls() {
        RagProperties properties = new RagProperties();
        properties.getLlm().setBaseUrl("  ");
        properties.getLlm().setModel("");
        properties.getLlm().setApiKey("");
        LiveAgentRuntime runtime = new LiveAgentRuntime(properties);
        assertFalse(runtime.available());
        assertEquals(3, runtime.missingConfigItems().size());
        assertTrue(runtime.missingConfigItems().stream().anyMatch(item -> item.contains("LLM_BASE_URL")));
        assertTrue(runtime.missingConfigItems().stream().anyMatch(item -> item.contains("LLM_MODEL")));
        assertTrue(runtime.missingConfigItems().stream().anyMatch(item -> item.contains("LLM_API_KEY")));
        ModelInvocationException error = assertThrows(ModelInvocationException.class, () -> runtime.answer("q"));
        assertEquals("MODEL_CONFIG_MISSING", error.code());
        assertTrue(error.getMessage().contains("LLM_MODEL"));
    }

    @Test
    void compatibleBaseUrlPathJoiningSupportsVersionedEndpointsAndCustomPath() throws Exception {
        try (StubOpenAiServer stub = new StubOpenAiServer()) {
            // Base URL ending with /v1 keeps /v1/chat/completions.
            RagProperties properties = properties(stub);
            LiveAgentRuntime runtime = new LiveAgentRuntime(properties);
            runtime.answer("q");
            assertEquals("/v1/chat/completions", stub.requests().get(0).path());

            // Provider version path such as /v4 or /compatible-mode/v1 is preserved.
            RagProperties v4 = properties(stub);
            v4.getLlm().setBaseUrl("http://127.0.0.1:" + stub.port() + "/api/paas/v4");
            new LiveAgentRuntime(v4).answer("q");
            assertEquals("/api/paas/v4/chat/completions",
                    stub.requests().get(stub.requests().size() - 1).path());

            RagProperties compatible = properties(stub);
            compatible.getLlm().setBaseUrl("http://127.0.0.1:" + stub.port() + "/compatible-mode/v1");
            new LiveAgentRuntime(compatible).answer("q");
            assertEquals("/compatible-mode/v1/chat/completions",
                    stub.requests().get(stub.requests().size() - 1).path());

            // Explicit endpoint path overrides the default.
            RagProperties custom = properties(stub);
            custom.getLlm().setBaseUrl("http://127.0.0.1:" + stub.port());
            custom.getLlm().setEndpointPath("/custom/llm/chat");
            new LiveAgentRuntime(custom).answer("q");
            assertEquals("/custom/llm/chat", stub.requests().get(stub.requests().size() - 1).path());
        }
    }

    @Test
    void providerExtensionParametersCanBeConfigured() throws Exception {
        try (StubOpenAiServer stub = new StubOpenAiServer()) {
            RagProperties properties = properties(stub);
            properties.getLlm().setEnableThinking(true);
            properties.getLlm().getExtraBody().put("top_k", 5);
            LiveAgentRuntime runtime = new LiveAgentRuntime(properties);
            runtime.answer("q");
            var body = stub.requests().get(0).body();
            assertTrue(body.path("enable_thinking").asBoolean(false));
            assertEquals(5, body.path("top_k").asInt());
            assertNotNull(body.get("messages"));
        }
    }
}