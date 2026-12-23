package com.agentic.rag.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.agentic.rag.config.DatasetCatalog;
import com.agentic.rag.config.ExecutionMode;
import com.agentic.rag.config.RagProperties;
import com.agentic.rag.config.ReadinessChecker;
import com.agentic.rag.domain.Evidence;
import com.agentic.rag.domain.Stage;
import com.agentic.rag.model.AnswerGateway;
import com.agentic.rag.model.EvidenceJudge;
import com.agentic.rag.model.GroundedAnswerService;
import com.agentic.rag.model.JudgeGateway;
import com.agentic.rag.model.ModelInvocationException;
import com.agentic.rag.retrieval.RetrievalException;
import com.agentic.rag.retrieval.Retriever;
import com.agentic.rag.retrieval.RetrieverRegistry;
import com.agentic.rag.support.TestSupport;
import com.agentic.rag.workflow.RagWorkflow;
import java.util.List;
import org.junit.jupiter.api.Test;

class RagServiceTest {

    private static RagService service(
            Retriever dense,
            Retriever linear,
            Retriever light,
            JudgeGateway judgeGateway,
            AnswerGateway answerGateway,
            ReadinessChecker readiness,
            long timeoutMs) {
        RagWorkflow workflow = new RagWorkflow(
                new RetrieverRegistry(dense, linear, light),
                new EvidenceJudge(judgeGateway),
                new GroundedAnswerService(answerGateway));
        RagProperties properties = new RagProperties();
        properties.getTimeout().setRequestMs(timeoutMs);
        return new RagService(workflow, properties, ExecutionMode.LIVE, readiness);
    }

    private static RagService demoService(
            Retriever dense, Retriever linear, Retriever light, JudgeGateway judge, AnswerGateway answer) {
        return service(dense, linear, light, judge, answer, command -> List.of(), 5000);
    }

    @Test
    void invalidRequestsAreRejected() {
        RagService service = demoService(
                (q, d) -> List.of(), (q, d) -> List.of(), (q, d) -> List.of(),
                prompt -> TestSupport.judgeJson(false, "x", List.of(), List.of()), prompt -> "x [1]");
        assertEquals("query 不能为空",
                assertThrows(InvalidRequestException.class,
                        () -> service.ask(new RagRequest("   ", "hotpotqa", "light", false))).getMessage());
        assertTrue(assertThrows(InvalidRequestException.class,
                        () -> service.ask(new RagRequest("q", "unknown", "light", false))).getMessage().contains("dataset"));
        assertTrue(assertThrows(InvalidRequestException.class,
                        () -> service.ask(new RagRequest("q", "hotpotqa", "deep", false))).getMessage().contains("maxStage"));
    }

    @Test
    void requestDefaultsAreApplied() {
        RagRequest request = new RagRequest("q", null, null, null);
        assertEquals("hotpotqa", request.dataset());
        assertEquals("light", request.maxStage());
        assertEquals(false, request.retrieveOnly());
    }

    @Test
    void readinessMissingItemsReturn502WithoutRunningWorkflow() {
        RagService service = service(
                (q, d) -> {
                    throw new AssertionError("retrievers must not run when readiness fails");
                },
                (q, d) -> List.of(),
                (q, d) -> List.of(),
                prompt -> {
                    throw new AssertionError("judge must not run when readiness fails");
                },
                prompt -> "x [1]",
                command -> List.of("LLM_MODEL（或 AGENTIC_RAG_LLM_MODEL）", "LIGHTRAG_INDEX_ROOT 下缺少数据集 hotpotqa 的 LightRAG 索引"),
                5000);
        RagResult result = service.ask(new RagRequest("q", null, null, null));
        assertEquals(502, result.httpStatus());
        RagResponse body = result.body();
        assertEquals("error", body.status());
        assertEquals("DEPENDENCY_NOT_CONFIGURED", body.errorCode());
        assertNotNull(body.requestId());
        assertEquals("live", body.mode());
        assertTrue(body.errorMessage().contains("LLM_MODEL"));
        assertTrue(body.errorMessage().contains("LightRAG 索引"));
        assertEquals(2, body.missingInfo().size());
        assertTrue(body.stageHistory().isEmpty());
        assertNull(body.answer());
    }

    @Test
    void answeredResponseContainsRequiredFieldsAndTrace() {
        Evidence dense = TestSupport.evidence(
                "dense:d1", "The 1925 Birthday Honours were made by George V.", "d1", "dense-source", Stage.DENSE);
        Evidence linear = TestSupport.evidence(
                "linear:l1", "George V was born in 1865.", "l1", "linear-source", Stage.LINEAR);
        RagService service = demoService(
                (q, d) -> List.of(dense),
                (q, d) -> List.of(linear),
                (q, d) -> List.of(),
                prompt -> TestSupport.judgeJson(true, "充分", List.of(), List.of(1)),
                prompt -> "乔治五世出生于 1865 年。[1]");
        RagResult result = service.ask(new RagRequest("问题", "musique", "light", false));
        assertEquals(200, result.httpStatus());
        RagResponse body = result.body();
        assertEquals("answered", body.status());
        assertEquals("live", body.mode());
        assertEquals("dense", body.currentStage());
        assertEquals("问题", body.query());
        assertEquals("musique", body.dataset());
        assertEquals("light", body.maxStage());
        assertEquals("乔治五世出生于 1865 年。[1]", body.answer());
        assertEquals(List.of("d1"), body.answerSourceIds());
        assertEquals(1, body.sources().size());
        RagResponse.SourceItem source = body.sources().get(0);
        assertEquals(1, source.number());
        assertEquals("d1", source.sourceId());
        assertEquals("dense-source", source.sourceRef());
        assertEquals("dense", source.stage());
        assertTrue(source.excerpt().contains("George V"));
        assertTrue(body.missingInfo().isEmpty());
        assertEquals(List.of("retrieve", "judge", "answer"),
                body.stageHistory().stream().map(event -> event.node()).toList());
        assertTrue(body.elapsedMs() >= 0);
        assertNull(body.errorCode());
    }

    @Test
    void citedSourcesAreNumberedFromAnswerEvidence() {
        Evidence g1 = TestSupport.evidence(
                "light:g1", "LightRAG local 证据：乔治五世于 1865 年出生。", "g1", "local-source", Stage.LIGHT);
        Evidence l1 = TestSupport.evidence(
                "linear:l1", "alpha 相关：乔治五世出生于 1865 年 6 月 3 日。", "l1", "linear-source", Stage.LINEAR);
        // Light judge selects [3,1] from ordered [g1, d1, l1] => answer evidence [l1, g1].
        RagService service = demoService(
                (q, d) -> List.of(TestSupport.evidence("dense:d1", "alpha", "d1", "dense-source", Stage.DENSE)),
                (q, d) -> List.of(l1),
                (q, d) -> List.of(g1),
                new JudgeGateway() {
                    private int call;

                    @Override
                    public String judge(String prompt) {
                        call++;
                        if (call == 1) {
                            return TestSupport.judgeJson(false, "缺少年份", List.of("出生年份"), List.of());
                        }
                        if (call == 2) {
                            return TestSupport.judgeJson(false, "缺少关联", List.of("关联"), List.of());
                        }
                        return TestSupport.judgeJson(true, "充分", List.of(), List.of(3, 1));
                    }
                },
                prompt -> "结论。[1][2]");
        RagResult result = service.ask(new RagRequest("alpha", "hotpotqa", "light", false));
        assertEquals(200, result.httpStatus());
        RagResponse body = result.body();
        assertEquals("answered", body.status());
        assertEquals("light", body.currentStage());
        assertEquals(List.of("l1", "g1"), body.answerSourceIds());
        assertEquals(2, body.sources().size());
        assertEquals(1, body.sources().get(0).number());
        assertEquals("l1", body.sources().get(0).sourceId());
        assertEquals("linear", body.sources().get(0).stage());
        assertEquals(2, body.sources().get(1).number());
        assertEquals("g1", body.sources().get(1).sourceId());
        assertEquals("light", body.sources().get(1).stage());
        assertEquals(List.of("dense", "linear", "light"),
                body.stageHistory().stream()
                        .filter(event -> "retrieve".equals(event.node()))
                        .map(event -> event.stage().value())
                        .toList());
    }

    @Test
    void insufficientResponseHasChineseExplanationAndMissingInfo() {
        RagService service = demoService(
                (q, d) -> List.of(TestSupport.evidence("dense:d1", "alpha", "d1", "ref-d", Stage.DENSE)),
                (q, d) -> List.of(),
                (q, d) -> List.of(),
                prompt -> TestSupport.judgeJson(false, "证据不足", List.of("关键事实"), List.of()),
                prompt -> {
                    throw new AssertionError("answer model must not be called");
                });
        RagResult result = service.ask(new RagRequest("alpha", "hotpotqa", "linear", false));
        assertEquals(200, result.httpStatus());
        RagResponse body = result.body();
        assertEquals("insufficient", body.status());
        assertTrue(body.answer().contains("证据不足"));
        assertTrue(body.answer().contains("缺少：关键事实"));
        assertTrue(body.answerSourceIds().isEmpty());
        assertTrue(body.sources().isEmpty());
        assertEquals(List.of("关键事实"), body.missingInfo());
        assertEquals("linear", body.currentStage());
        assertTrue(body.stageHistory().stream().noneMatch(event -> "answer".equals(event.node())));
    }

    @Test
    void technicalFailureReturns502WithRequestIdAndHistory() {
        RetrievalException timeout = new RetrievalException("MCP_TIMEOUT", "检索工具响应超时");
        RagService service = demoService(
                (q, d) -> {
                    throw timeout;
                },
                (q, d) -> {
                    throw timeout;
                },
                (q, d) -> {
                    throw timeout;
                },
                prompt -> {
                    throw new AssertionError("judge must not be called");
                },
                prompt -> "x [1]");
        RagResult result = service.ask(new RagRequest("alpha", "hotpotqa", "light", false));
        assertEquals(502, result.httpStatus());
        RagResponse body = result.body();
        assertEquals("error", body.status());
        assertEquals("DEPENDENCY_FAILURE", body.errorCode());
        assertNotNull(body.requestId());
        assertEquals("light", body.failedStage());
        assertEquals(8, body.stageHistory().size());
        assertNull(body.answer());
        assertTrue(body.answerSourceIds().isEmpty());
    }

    @Test
    void answerCitationErrorsReturnControlled502WithoutAnswer() {
        Evidence dense = TestSupport.evidence("dense:d1", "alpha", "d1", "ref-d", Stage.DENSE);
        RagService zeroService = demoService(
                (q, d) -> List.of(dense),
                (q, d) -> List.of(),
                (q, d) -> List.of(),
                prompt -> TestSupport.judgeJson(true, "充分", List.of(), List.of(1)),
                prompt -> "引用无效。[0]");
        RagResult zero = zeroService.ask(new RagRequest("alpha", "hotpotqa", "light", false));
        assertEquals(502, zero.httpStatus());
        assertEquals("ANSWER_CITATION_ZERO", zero.body().errorCode());
        assertNull(zero.body().answer());
        assertTrue(zero.body().errorMessage().contains("引用校验"));
        assertTrue(zero.body().stageHistory().stream().anyMatch(event -> "ANSWER_CITATION_ZERO".equals(event.errorCode())));

        RagService noCitationService = demoService(
                (q, d) -> List.of(dense),
                (q, d) -> List.of(),
                (q, d) -> List.of(),
                prompt -> TestSupport.judgeJson(true, "充分", List.of(), List.of(1)),
                prompt -> "没有引用。");
        RagResult none = noCitationService.ask(new RagRequest("alpha", "hotpotqa", "light", false));
        assertEquals(502, none.httpStatus());
        assertEquals("ANSWER_NO_CITATIONS", none.body().errorCode());
        assertNull(none.body().answer());

        RagService outOfRangeService = demoService(
                (q, d) -> List.of(dense),
                (q, d) -> List.of(),
                (q, d) -> List.of(),
                prompt -> TestSupport.judgeJson(true, "充分", List.of(), List.of(1)),
                prompt -> "越界引用。[2]");
        RagResult outOfRange = outOfRangeService.ask(new RagRequest("alpha", "hotpotqa", "light", false));
        assertEquals(502, outOfRange.httpStatus());
        assertEquals("ANSWER_CITATION_OUT_OF_RANGE", outOfRange.body().errorCode());
        assertNull(outOfRange.body().answer());
    }

    @Test
    void retrieveOnlyReturnsDenseEvidenceAndErrorsAre502() {
        Evidence dense = TestSupport.evidence("dense:d1", "alpha", "d1", "ref-d", Stage.DENSE);
        RagService service = demoService(
                (q, d) -> List.of(dense),
                (q, d) -> {
                    throw new AssertionError("linear must not run for retrieveOnly");
                },
                (q, d) -> {
                    throw new AssertionError("light must not run for retrieveOnly");
                },
                prompt -> {
                    throw new AssertionError("judge must not run for retrieveOnly");
                },
                prompt -> {
                    throw new AssertionError("answer must not run for retrieveOnly");
                });
        RagResult result = service.ask(new RagRequest("alpha", "hotpotqa", "light", true));
        assertEquals(200, result.httpStatus());
        assertEquals("retrieved", result.body().status());
        assertEquals("dense", result.body().currentStage());
        assertNull(result.body().answer());
        assertEquals(1, result.body().sources().size());
        assertEquals("d1", result.body().sources().get(0).sourceId());
        assertEquals(1, result.body().stageHistory().size());

        RagService failing = demoService(
                (q, d) -> {
                    throw new RetrievalException("MCP_TIMEOUT", "检索工具响应超时");
                },
                (q, d) -> List.of(),
                (q, d) -> List.of(),
                prompt -> "x [1]",
                prompt -> "x [1]");
        RagResult error = failing.ask(new RagRequest("alpha", "hotpotqa", "light", true));
        assertEquals(502, error.httpStatus());
        assertEquals("MCP_TIMEOUT", error.body().errorCode());
        assertEquals("dense", error.body().failedStage());
        assertEquals(1, error.body().stageHistory().size());
    }

    @Test
    void overallTimeoutReturns504WithRequestIdAndPartialHistory() {
        Evidence dense = TestSupport.evidence("dense:d1", "alpha", "d1", "ref-d", Stage.DENSE);
        RagService service = service(
                (q, d) -> List.of(dense),
                (q, d) -> List.of(),
                (q, d) -> List.of(),
                prompt -> {
                    try {
                        Thread.sleep(3000);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new ModelInvocationException("MODEL_CALL_FAILED", "模型调用失败");
                    }
                    return TestSupport.judgeJson(true, "充分", List.of(), List.of(1));
                },
                prompt -> "x [1]",
                command -> List.of(),
                250);
        long started = System.nanoTime();
        RagResult result = service.ask(new RagRequest("alpha", "hotpotqa", "light", false));
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        assertEquals(504, result.httpStatus());
        RagResponse body = result.body();
        assertEquals("error", body.status());
        assertEquals("REQUEST_TIMEOUT", body.errorCode());
        assertNotNull(body.requestId());
        assertEquals("dense", body.currentStage());
        assertEquals("dense", body.failedStage());
        assertTrue(body.errorMessage().contains("整体等待时间"));
        assertFalse(body.stageHistory().isEmpty(), "retrieve event should already be recorded");
        assertEquals("retrieve", body.stageHistory().get(0).node());
        assertTrue(elapsedMs < 2500, "request should return promptly after timeout, was " + elapsedMs + "ms");
    }

    @Test
    void unknownDatasetForRetrieversIsNeverAcceptedFromRequest() {
        // Requests can only reference catalog names; arbitrary script/path strings are rejected as dataset.
        RagService service = demoService(
                (q, d) -> List.of(), (q, d) -> List.of(), (q, d) -> List.of(),
                prompt -> TestSupport.judgeJson(false, "x", List.of(), List.of()), prompt -> "x [1]");
        assertThrows(InvalidRequestException.class,
                () -> service.ask(new RagRequest("q", "C:\\Windows\\system32\\cmd.exe", "light", false)));
        assertEquals(3, DatasetCatalog.all().size());
    }
}