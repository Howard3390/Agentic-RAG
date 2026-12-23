package com.agentic.rag.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.agentic.rag.config.DatasetCatalog;
import com.agentic.rag.domain.Evidence;
import com.agentic.rag.domain.RagState;
import com.agentic.rag.domain.Stage;
import com.agentic.rag.domain.StageEvent;
import com.agentic.rag.model.AnswerGateway;
import com.agentic.rag.model.EvidenceJudge;
import com.agentic.rag.model.GroundedAnswerService;
import com.agentic.rag.model.JudgeGateway;
import com.agentic.rag.retrieval.RetrievalException;
import com.agentic.rag.retrieval.Retriever;
import com.agentic.rag.retrieval.RetrieverRegistry;
import com.agentic.rag.support.TestSupport;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class RagWorkflowTest {

    private static final String QUERY_EN = "In which year was the King who made the 1925 Birthday Honours born?";

    private static Evidence d1() {
        return TestSupport.evidence(
                "dense:d1", "The 1925 Birthday Honours were made by George V.", "d1", "dense-source", Stage.DENSE);
    }

    private static Evidence l1() {
        return TestSupport.evidence("linear:l1", "George V was born in 1865.", "l1", "linear-source", Stage.LINEAR);
    }

    private static Evidence g1() {
        return TestSupport.evidence("light:g1", "George V was born in 1865.", "g1", "local-source", Stage.LIGHT);
    }

    private static final class StubRetriever implements Retriever {
        final List<Evidence> evidence;
        final RuntimeException failure;
        final AtomicInteger calls = new AtomicInteger();
        final List<String> queries = new CopyOnWriteArrayList<>();

        StubRetriever(List<Evidence> evidence) {
            this(evidence, null);
        }

        StubRetriever(List<Evidence> evidence, RuntimeException failure) {
            this.evidence = evidence == null ? List.of() : List.copyOf(evidence);
            this.failure = failure;
        }

        @Override
        public List<Evidence> search(String query, DatasetCatalog.DatasetEntry dataset) {
            calls.incrementAndGet();
            queries.add(query);
            if (failure != null) {
                throw failure;
            }
            return evidence;
        }
    }

    private static final JudgeGateway UNEXPECTED_JUDGE = prompt -> {
        throw new AssertionError("Judge model must not be called in this scenario");
    };

    private static final AnswerGateway UNEXPECTED_ANSWER = prompt -> {
        throw new AssertionError("Answer model must not be called in this scenario");
    };

    private static RagState run(
            String query,
            Stage maxStage,
            boolean retrieveOnly,
            Retriever dense,
            Retriever linear,
            Retriever light,
            JudgeGateway judgeGateway,
            AnswerGateway answerGateway) {
        DatasetCatalog.DatasetEntry dataset = TestSupport.dataset();
        RagWorkflow workflow = new RagWorkflow(
                new RetrieverRegistry(dense, linear, light),
                new EvidenceJudge(judgeGateway),
                new GroundedAnswerService(answerGateway));
        RagState state = new RagState("req-test", "test", query, dataset.apiName(), maxStage, retrieveOnly);
        workflow.run(new RagCommand(query, dataset, maxStage, retrieveOnly), state);
        return state;
    }

    private static List<StageEvent> events(RagState state, String node) {
        return state.stageHistory().stream().filter(event -> node.equals(event.node())).toList();
    }

    private static List<StageEvent> retrievals(RagState state) {
        return events(state, "retrieve");
    }

    @Test
    void denseSufficientStopsEarlyAndAnswersOnce() {
        StubRetriever dense = new StubRetriever(List.of(d1()));
        StubRetriever linear = new StubRetriever(List.of(l1()));
        StubRetriever light = new StubRetriever(List.of(g1()));
        AtomicInteger judgeCalls = new AtomicInteger();
        AtomicInteger answerCalls = new AtomicInteger();
        RagState state = run(
                QUERY_EN,
                Stage.LIGHT,
                false,
                dense,
                linear,
                light,
                prompt -> {
                    judgeCalls.incrementAndGet();
                    return TestSupport.judgeJson(true, "证据充分", List.of(), List.of(1));
                },
                prompt -> {
                    answerCalls.incrementAndGet();
                    return "测试回答。[1]";
                });

        assertEquals(1, dense.calls.get());
        assertEquals(0, linear.calls.get());
        assertEquals(0, light.calls.get());
        assertEquals(1, judgeCalls.get());
        assertEquals(1, answerCalls.get());
        assertTrue(state.sufficient());
        assertEquals(Stage.DENSE, state.currentStage());
        assertEquals("测试回答。[1]", state.answer());
        assertEquals(List.of("d1"), state.answerSourceIds());
        assertEquals(List.of("dense:d1"), state.answerEvidence().stream().map(Evidence::evidenceId).toList());
        assertTrue(state.evidencePool().items().isEmpty());
        assertEquals(List.of(d1()), state.stageEvidence().get(Stage.DENSE));
        assertEquals(List.of("retrieve", "judge", "answer"),
                state.stageHistory().stream().map(StageEvent::node).toList());
        StageEvent retrieve = state.stageHistory().get(0);
        assertEquals("lightrag_dense", retrieve.tool());
        assertEquals(1, retrieve.evidenceCount());
        assertTrue(retrieve.elapsedMs() >= 0);
        assertFalse(state.technicalFailure());
        assertNull(state.judgeErrorCode());
        assertNull(state.answerErrorCode());
    }

    @Test
    void denseInsufficientAdvancesToLinearAndPreservesPool() {
        StubRetriever dense = new StubRetriever(List.of(d1()));
        StubRetriever linear = new StubRetriever(List.of(l1()));
        StubRetriever light = new StubRetriever(List.of(g1()));
        AtomicInteger judgeCalls = new AtomicInteger();
        RagState state = run(
                QUERY_EN,
                Stage.LIGHT,
                false,
                dense,
                linear,
                light,
                prompt -> {
                    int call = judgeCalls.incrementAndGet();
                    if (call == 1) {
                        return TestSupport.judgeJson(false, "缺少出生年份", List.of("出生年份"), List.of());
                    }
                    return TestSupport.judgeJson(true, "两条证据可以回答", List.of(), List.of(1, 2));
                },
                prompt -> "乔治五世出生于1865年。[1][2]");

        assertEquals(Stage.LINEAR, state.currentStage());
        assertEquals(1, dense.calls.get());
        assertEquals(1, linear.calls.get());
        assertEquals(0, light.calls.get());
        assertEquals(2, judgeCalls.get());
        assertEquals(List.of("dense:d1"), state.evidencePool().items().stream().map(Evidence::evidenceId).toList());
        assertEquals(List.of(l1()), state.currentEvidence());
        assertEquals(List.of(d1()), state.stageEvidence().get(Stage.DENSE));
        assertEquals(List.of(l1()), state.stageEvidence().get(Stage.LINEAR));
        assertEquals(List.of("缺少出生年份", "两条证据可以回答"),
                events(state, "judge").stream().map(StageEvent::reason).toList());
        assertEquals(List.of("d1", "l1"), state.answerSourceIds());
        assertTrue(state.sufficient());
        assertEquals(List.of("dense:d1", "linear:l1"),
                state.answerEvidence().stream().map(Evidence::evidenceId).toList());
        List<StageEvent> compressEvents = events(state, "compress");
        assertEquals(1, compressEvents.size());
        assertEquals(1, compressEvents.get(0).keptCount());
        assertEquals(Stage.DENSE, compressEvents.get(0).stage());
    }

    @Test
    void thirdStagePriorityAndCitationReorder() {
        StubRetriever dense = new StubRetriever(List.of(d1()));
        StubRetriever linear = new StubRetriever(List.of(l1()));
        StubRetriever light = new StubRetriever(List.of(g1()));
        List<String> judgePrompts = new CopyOnWriteArrayList<>();
        AtomicInteger judgeCalls = new AtomicInteger();
        List<String> answerPrompts = new CopyOnWriteArrayList<>();
        RagState state = run(
                QUERY_EN,
                Stage.LIGHT,
                false,
                dense,
                linear,
                light,
                prompt -> {
                    judgePrompts.add(prompt);
                    int call = judgeCalls.incrementAndGet();
                    return switch (call) {
                        case 1 -> TestSupport.judgeJson(false, "缺少出生年份", List.of("出生年份"), List.of());
                        case 2 -> TestSupport.judgeJson(false, "缺少直接关联", List.of("关联证据"), List.of());
                        default -> TestSupport.judgeJson(true, "测试第三阶段判断", List.of(), List.of(3, 1));
                    };
                },
                prompt -> {
                    answerPrompts.add(prompt);
                    return "1865。[1][2]";
                });

        assertEquals(1, dense.calls.get());
        assertEquals(1, linear.calls.get());
        assertEquals(1, light.calls.get());
        assertEquals(3, judgeCalls.get());
        assertEquals(Stage.LIGHT, state.currentStage());
        assertEquals(List.of("dense:d1", "linear:l1"),
                state.evidencePool().items().stream().map(Evidence::evidenceId).toList());
        assertEquals(List.of("light:g1"),
                state.currentEvidence().stream().map(Evidence::evidenceId).toList());
        assertEquals(List.of(Stage.DENSE, Stage.LINEAR, Stage.LIGHT),
                retrievals(state).stream().map(StageEvent::stage).toList());

        // Dense judge sees only current evidence.
        assertTrue(judgePrompts.get(0).contains("[1] chunk_id=d1 source=dense-source"));
        // Linear judge sees pool + current: [1]=d1, [2]=l1.
        int linearD1 = judgePrompts.get(1).indexOf("[1] chunk_id=d1 source=dense-source");
        int linearL1 = judgePrompts.get(1).indexOf("[2] chunk_id=l1 source=linear-source");
        assertTrue(linearD1 >= 0 && linearL1 > linearD1);
        // Light judge sees current + pool: [1]=g1, [2]=d1, [3]=l1 (third-stage priority).
        String lightPrompt = judgePrompts.get(2);
        int gPos = lightPrompt.indexOf("[1] chunk_id=g1 source=local-source");
        int dPos = lightPrompt.indexOf("[2] chunk_id=d1 source=dense-source");
        int lPos = lightPrompt.indexOf("[3] chunk_id=l1 source=linear-source");
        assertTrue(gPos >= 0 && dPos > gPos && lPos > dPos);

        // Judge selected [3,1] from [g1,d1,l1] => l1, g1; answer receives them renumbered from 1.
        assertEquals(List.of("linear:l1", "light:g1"),
                state.answerEvidence().stream().map(Evidence::evidenceId).toList());
        String answerPrompt = answerPrompts.get(0);
        int answerFirst = answerPrompt.indexOf("[1] chunk_id=l1 source=linear-source");
        int answerSecond = answerPrompt.indexOf("[2] chunk_id=g1 source=local-source");
        assertTrue(answerFirst >= 0 && answerSecond > answerFirst);
        assertFalse(answerPrompt.contains("[3]"));
        assertEquals("1865。[1][2]", state.answer());
        assertEquals(List.of("l1", "g1"), state.answerSourceIds());
        assertEquals(List.of(1, 2), state.citedNumbers());
        assertTrue(state.sufficient());
    }

    @Test
    void sufficientLinearEvidenceSkipsLocal() {
        StubRetriever dense = new StubRetriever(List.of(d1()));
        StubRetriever linear = new StubRetriever(List.of(l1()));
        StubRetriever local = new StubRetriever(List.of(g1()));
        AtomicInteger judgeCalls = new AtomicInteger();
        RagState state = run(
                QUERY_EN,
                Stage.LIGHT,
                false,
                dense,
                linear,
                local,
                prompt -> {
                    int call = judgeCalls.incrementAndGet();
                    if (call == 1) {
                        return TestSupport.judgeJson(false, "不足", List.of("出生年份"), List.of());
                    }
                    return TestSupport.judgeJson(true, "Linear 足够", List.of(), List.of(2));
                },
                prompt -> "答案。[1]");

        assertEquals(Stage.LINEAR, state.currentStage());
        assertEquals(0, local.calls.get());
        assertEquals(List.of("linear:l1"),
                state.answerEvidence().stream().map(Evidence::evidenceId).toList());
        assertEquals(List.of("l1"), state.answerSourceIds());
    }

    @Test
    void allStagesInsufficientRefusesWithoutCallingAnswerModel() {
        String query = "alpha beta question";
        StubRetriever dense = new StubRetriever(List.of(
                TestSupport.evidence("dense:d1", "alpha one", "d1", "ref-d", Stage.DENSE)));
        StubRetriever linear = new StubRetriever(List.of(
                TestSupport.evidence("linear:l1", "beta two", "l1", "ref-l", Stage.LINEAR)));
        StubRetriever light = new StubRetriever(List.of(
                TestSupport.evidence("light:g1", "alpha beta three", "g1", "ref-g", Stage.LIGHT)));
        AtomicInteger judgeCalls = new AtomicInteger();
        RagState state = run(
                query,
                Stage.LIGHT,
                false,
                dense,
                linear,
                light,
                prompt -> {
                    judgeCalls.incrementAndGet();
                    return TestSupport.judgeJson(false, "证据不足", List.of("关键事实"), List.of());
                },
                UNEXPECTED_ANSWER);

        assertEquals(1, dense.calls.get());
        assertEquals(1, linear.calls.get());
        assertEquals(1, light.calls.get());
        assertEquals(3, judgeCalls.get());
        assertFalse(state.sufficient());
        assertEquals(Stage.LIGHT, state.currentStage());
        assertEquals(2, state.evidencePool().size(), "pool only receives compressed evidence when a further stage exists");
        assertEquals("当前已接入的检索阶段证据不足，无法可靠回答。 缺少：关键事实。", state.answer());
        assertTrue(state.answerSourceIds().isEmpty());
        assertFalse(state.technicalFailure());
        assertTrue(events(state, "compress").stream().map(StageEvent::keptCount).toList()
                .equals(List.of(1, 1)));
        assertEquals(
                List.of("retrieve", "judge", "compress", "retrieve", "judge", "compress", "retrieve", "judge"),
                state.stageHistory().stream().map(StageEvent::node).toList());
    }

    @Test
    void maxStageLimitsCascade() {
        String query = "alpha";
        StubRetriever dense = new StubRetriever(List.of(
                TestSupport.evidence("dense:d1", "alpha", "d1", "ref-d", Stage.DENSE)));
        StubRetriever linear = new StubRetriever(List.of(
                TestSupport.evidence("linear:l1", "alpha", "l1", "ref-l", Stage.LINEAR)));
        StubRetriever light = new StubRetriever(List.of(
                TestSupport.evidence("light:g1", "alpha", "g1", "ref-g", Stage.LIGHT)));
        JudgeGateway insufficient = prompt -> TestSupport.judgeJson(false, "不足", List.of("出生年份"), List.of());

        RagState linearCapped = run(query, Stage.LINEAR, false, dense, linear, light, insufficient, UNEXPECTED_ANSWER);
        assertEquals(1, dense.calls.get());
        assertEquals(1, linear.calls.get());
        assertEquals(0, light.calls.get());
        assertEquals(Stage.LINEAR, linearCapped.currentStage());
        assertEquals("当前已接入的检索阶段证据不足，无法可靠回答。 缺少：出生年份。", linearCapped.answer());

        StubRetriever dense2 = new StubRetriever(List.of(
                TestSupport.evidence("dense:d1", "alpha", "d1", "ref-d", Stage.DENSE)));
        StubRetriever linear2 = new StubRetriever(List.of());
        StubRetriever light2 = new StubRetriever(List.of());
        RagState denseCapped = run(query, Stage.DENSE, false, dense2, linear2, light2, insufficient, UNEXPECTED_ANSWER);
        assertEquals(1, dense2.calls.get());
        assertEquals(0, linear2.calls.get());
        assertEquals(0, light2.calls.get());
        assertEquals(Stage.DENSE, denseCapped.currentStage());
    }

    @Test
    void retrieveOnlyRunsOnlyDense() {
        StubRetriever dense = new StubRetriever(List.of(d1()));
        StubRetriever linear = new StubRetriever(List.of(l1()));
        StubRetriever light = new StubRetriever(List.of(g1()));
        RagState state = run(QUERY_EN, Stage.LIGHT, true, dense, linear, light, UNEXPECTED_JUDGE, UNEXPECTED_ANSWER);

        assertEquals(1, dense.calls.get());
        assertEquals(0, linear.calls.get());
        assertEquals(0, light.calls.get());
        assertEquals(Stage.DENSE, state.currentStage());
        assertEquals(List.of(d1()), state.currentEvidence());
        assertTrue(state.evidencePool().items().isEmpty());
        assertEquals(1, state.stageHistory().size());
        assertEquals("retrieve", state.stageHistory().get(0).node());
        assertEquals("lightrag_dense", state.stageHistory().get(0).tool());
        assertNull(state.answer());
        assertFalse(state.sufficient());
        assertFalse(state.hasDependencyErrors());
    }

    @Test
    void emptyResultsAndEmptyPoolSkipJudge() {
        StubRetriever dense = new StubRetriever(List.of());
        StubRetriever linear = new StubRetriever(List.of());
        StubRetriever light = new StubRetriever(List.of());
        RagState state = run("alpha", Stage.LIGHT, false, dense, linear, light, UNEXPECTED_JUDGE, UNEXPECTED_ANSWER);

        assertEquals(1, dense.calls.get());
        assertEquals(1, linear.calls.get());
        assertEquals(1, light.calls.get());
        List<StageEvent> judgeEvents = events(state, "judge");
        assertEquals(3, judgeEvents.size());
        assertTrue(judgeEvents.stream().allMatch(event -> Boolean.TRUE.equals(event.skipped())));
        assertTrue(judgeEvents.stream().allMatch(event -> event.errorCode() == null));
        assertTrue(judgeEvents.get(0).reason().contains("没有检索到片段"));
        assertTrue(events(state, "compress").stream().allMatch(event -> event.keptCount() == 0));
        assertFalse(state.technicalFailure());
        assertTrue(state.answer().startsWith("当前已接入的检索阶段证据不足"));
        assertEquals(Stage.LIGHT, state.currentStage());
    }

    @Test
    void retrievalFailureSkipsJudgeAndContinuesWithinMaxStage() {
        StubRetriever dense = new StubRetriever(List.of(), new RetrievalException("MCP_TIMEOUT", "检索工具响应超时"));
        StubRetriever linear = new StubRetriever(List.of(l1()));
        StubRetriever light = new StubRetriever(List.of(g1()));
        AtomicInteger judgeCalls = new AtomicInteger();
        RagState state = run(
                QUERY_EN,
                Stage.LIGHT,
                false,
                dense,
                linear,
                light,
                prompt -> {
                    judgeCalls.incrementAndGet();
                    return TestSupport.judgeJson(true, "Linear 证据充分", List.of(), List.of(1));
                },
                prompt -> "答案。[1]");

        assertEquals(1, dense.calls.get());
        assertEquals(1, linear.calls.get());
        assertEquals(0, light.calls.get());
        assertEquals(1, judgeCalls.get(), "Judge must be skipped for the failed dense round");
        List<StageEvent> retrievals = retrievals(state);
        assertEquals("MCP_TIMEOUT", retrievals.get(0).errorCode());
        StageEvent denseJudge = events(state, "judge").get(0);
        assertTrue(Boolean.TRUE.equals(denseJudge.skipped()));
        assertEquals("MCP_TIMEOUT", denseJudge.errorCode());
        assertTrue(state.sufficient());
        assertEquals("答案。[1]", state.answer());
        assertTrue(state.anyValidJudgement());
        assertEquals(Stage.DENSE, state.failedStage());
        assertFalse(state.technicalFailure());
    }

    @Test
    void judgeInvalidJsonContinuesToNextStage() {
        String query = "alpha";
        StubRetriever dense = new StubRetriever(List.of(
                TestSupport.evidence("dense:d1", "alpha evidence", "d1", "ref-d", Stage.DENSE)));
        StubRetriever linear = new StubRetriever(List.of(
                TestSupport.evidence("linear:l1", "beta evidence", "l1", "ref-l", Stage.LINEAR)));
        StubRetriever light = new StubRetriever(List.of());
        AtomicInteger judgeCalls = new AtomicInteger();
        RagState state = run(
                query,
                Stage.LIGHT,
                false,
                dense,
                linear,
                light,
                prompt -> {
                    int call = judgeCalls.incrementAndGet();
                    if (call == 1) {
                        return "这不是一个合法的 JSON 响应";
                    }
                    return TestSupport.judgeJson(true, "关联充分", List.of(), List.of(1, 2));
                },
                prompt -> "答案。[1][2]");

        assertEquals(2, judgeCalls.get());
        StageEvent denseJudge = events(state, "judge").get(0);
        assertEquals("JUDGE_INVALID_JSON", denseJudge.errorCode());
        assertFalse(Boolean.TRUE.equals(denseJudge.skipped()));
        assertFalse(denseJudge.sufficient());
        assertTrue(state.sufficient());
        assertEquals("答案。[1][2]", state.answer());
        assertEquals(List.of("d1", "l1"), state.answerSourceIds());
    }

    @Test
    void judgeInvalidIdsAreRecordedAsSchemaErrorAndContinues() {
        StubRetriever dense = new StubRetriever(List.of(d1()));
        StubRetriever linear = new StubRetriever(List.of(l1()));
        StubRetriever light = new StubRetriever(List.of());
        AtomicInteger judgeCalls = new AtomicInteger();
        RagState state = run(
                "gamma",
                Stage.LIGHT,
                false,
                dense,
                linear,
                light,
                prompt -> {
                    int call = judgeCalls.incrementAndGet();
                    if (call == 1) {
                        return "{\"sufficient\":true,\"reason\":\"x\",\"missing_info\":[],\"supporting_ids\":[99]}";
                    }
                    return TestSupport.judgeJson(true, "Linear 足够", List.of(), List.of(1));
                },
                prompt -> "答案。[1]");

        assertEquals("JUDGE_INVALID_SCHEMA", events(state, "judge").get(0).errorCode());
        assertTrue(state.sufficient());
        assertEquals(List.of("l1"), state.answerSourceIds());
    }

    @Test
    void technicalFailureWhenAllRetrievalsFail() {
        RetrievalException timeout = new RetrievalException("MCP_TIMEOUT", "检索工具响应超时");
        StubRetriever dense = new StubRetriever(List.of(), timeout);
        StubRetriever linear = new StubRetriever(List.of(), timeout);
        StubRetriever light = new StubRetriever(List.of(), timeout);
        RagState state = run("alpha", Stage.LIGHT, false, dense, linear, light, UNEXPECTED_JUDGE, UNEXPECTED_ANSWER);

        assertTrue(state.technicalFailure());
        assertFalse(state.anyValidJudgement());
        assertNull(state.answer());
        assertEquals(Stage.LIGHT, state.failedStage());
        assertEquals(3, retrievals(state).size());
        assertTrue(retrievals(state).stream().allMatch(event -> "MCP_TIMEOUT".equals(event.errorCode())));
        assertEquals(3, events(state, "judge").stream().filter(event -> "MCP_TIMEOUT".equals(event.errorCode())).count());
        assertEquals(List.of("dense", "linear", "light"), state.stageErrors().keySet().stream().map(Stage::value).toList());
    }

    @Test
    void technicalFailureWhenEveryJudgeFailsDependency() {
        StubRetriever dense = new StubRetriever(List.of(
                TestSupport.evidence("dense:d1", "alpha", "d1", "ref-d", Stage.DENSE)));
        StubRetriever linear = new StubRetriever(List.of(
                TestSupport.evidence("linear:l1", "alpha", "l1", "ref-l", Stage.LINEAR)));
        StubRetriever light = new StubRetriever(List.of(
                TestSupport.evidence("light:g1", "alpha", "g1", "ref-g", Stage.LIGHT)));
        AtomicInteger judgeCalls = new AtomicInteger();
        RagState state = run(
                "alpha",
                Stage.LIGHT,
                false,
                dense,
                linear,
                light,
                prompt -> {
                    judgeCalls.incrementAndGet();
                    return "not json";
                },
                UNEXPECTED_ANSWER);

        assertEquals(3, judgeCalls.get());
        assertTrue(state.technicalFailure());
        assertFalse(state.anyValidJudgement());
        assertNull(state.answer());
        assertEquals(Stage.LIGHT, state.failedStage());
        assertTrue(events(state, "judge").stream().allMatch(event -> "JUDGE_INVALID_JSON".equals(event.errorCode())));
    }

    @Test
    void validInsufficientThenLaterRetrievalFailuresRemainInsufficient() {
        StubRetriever dense = new StubRetriever(List.of(
                TestSupport.evidence("dense:d1", "alpha", "d1", "ref-d", Stage.DENSE)));
        StubRetriever linear = new StubRetriever(List.of(), new RetrievalException("MCP_TIMEOUT", "超时"));
        StubRetriever light = new StubRetriever(List.of(), new RetrievalException("MCP_TIMEOUT", "超时"));
        RagState state = run(
                "alpha",
                Stage.LIGHT,
                false,
                dense,
                linear,
                light,
                prompt -> TestSupport.judgeJson(false, "不足", List.of("关键事实"), List.of()),
                UNEXPECTED_ANSWER);

        assertTrue(state.anyValidJudgement());
        assertFalse(state.technicalFailure());
        assertEquals(Stage.LIGHT, state.failedStage());
        assertNotNull(state.answer());
        assertTrue(state.answer().contains("证据不足"));
        assertTrue(state.answer().contains("缺少：需要可核对的充分证据"));
        assertEquals(List.of("linear", "light"), state.stageErrors().keySet().stream().map(Stage::value).toList());
    }

    @Test
    void duplicateEvidenceIdsAreDeduplicatedInPool() {
        StubRetriever dense = new StubRetriever(List.of(
                TestSupport.evidence("dense:dup", "alpha first", "d1", "ref-d", Stage.DENSE)));
        StubRetriever linear = new StubRetriever(List.of(
                TestSupport.evidence("dense:dup", "alpha duplicate", "l1", "ref-l", Stage.LINEAR)));
        StubRetriever light = new StubRetriever(List.of());
        RagState state = run(
                "alpha",
                Stage.LIGHT,
                false,
                dense,
                linear,
                light,
                prompt -> TestSupport.judgeJson(false, "不足", List.of("关键事实"), List.of()),
                UNEXPECTED_ANSWER);

        assertEquals(1, state.evidencePool().size());
        assertEquals(List.of(1, 0), events(state, "compress").stream().map(StageEvent::keptCount).toList());
        assertEquals("first", state.evidencePool().items().get(0).content().split(" ")[1]);
    }

    @Test
    void longPassageKeyEvidenceIsKeptWithinBudget() {
        String passage = "background ".repeat(300) + "the key fact is 1865.";
        StubRetriever dense = new StubRetriever(List.of(
                new Evidence("light:chunk:c1", passage, "c1", "doc-1", Stage.DENSE, null)));
        List<String> prompts = new ArrayList<>();
        RagState state = run(
                "key fact",
                Stage.LIGHT,
                false,
                dense,
                new StubRetriever(List.of()),
                new StubRetriever(List.of()),
                prompt -> {
                    prompts.add(prompt);
                    return TestSupport.judgeJson(false, "不足", List.of("x"), List.of());
                },
                UNEXPECTED_ANSWER);
        assertTrue(prompts.get(0).contains("the key fact is 1865."));
        assertFalse(state.sufficient());
    }

    @Test
    void concurrentRequestsDoNotShareEvidenceOrHistory() throws Exception {
        int total = 6;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(total);
        List<Future<String>> futures = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            final int index = i;
            futures.add(pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                String query = "parallel-query-" + index;
                Retriever dense = (q, dataset) -> {
                    try {
                        Thread.sleep(25);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return List.of(new Evidence(
                            "dense:src-" + index,
                            "content for " + q + " in " + dataset.apiName(),
                            "src-" + index,
                            dataset.apiName() + "/doc-" + index,
                            Stage.DENSE,
                            null));
                };
                Retriever empty = (q, dataset) -> List.of();
                RagState state = run(
                        query,
                        Stage.LIGHT,
                        false,
                        dense,
                        empty,
                        empty,
                        prompt -> TestSupport.judgeJson(true, "充分", List.of(), List.of(1)),
                        prompt -> {
                            try {
                                Thread.sleep(10);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                            return "回答 " + TestSupport.queryFromPrompt(prompt) + "。[1]";
                        });
                assertEquals(1, state.answerSourceIds().size());
                return state.answer() + "|" + state.answerSourceIds().get(0) + "|" + state.evidencePool().size();
            }));
        }
        start.countDown();
        for (int i = 0; i < total; i++) {
            String result = futures.get(i).get(10, TimeUnit.SECONDS);
            assertEquals("回答 parallel-query-" + i + "。[1]|src-" + i + "|0", result);
        }
        pool.shutdownNow();
    }
}