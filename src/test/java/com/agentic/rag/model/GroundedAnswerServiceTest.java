package com.agentic.rag.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.agentic.rag.domain.Evidence;
import com.agentic.rag.domain.Stage;
import com.agentic.rag.support.TestSupport;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class GroundedAnswerServiceTest {

    private static Evidence ev(String id, Stage stage) {
        return TestSupport.evidence(id, "content " + id, id, "ref-" + id, stage);
    }

    @Test
    void answerEvidenceIsRenumberedFromOneAndCitationsMapBack() {
        AtomicReference<String> captured = new AtomicReference<>();
        GroundedAnswerService service = new GroundedAnswerService(prompt -> {
            captured.set(prompt);
            return "结论。[1][2]";
        });
        // Judge selected [3,1] from A, B, C => answer receives C, A renumbered from 1.
        Evidence a = ev("a", Stage.DENSE);
        Evidence c = ev("c", Stage.LINEAR);
        GroundedAnswerService.AnswerResult result = service.answer("原问题", List.of(c, a));
        assertEquals("结论。[1][2]", result.answer());
        assertEquals(List.of("c", "a"), result.sourceIds());
        assertEquals(List.of(1, 2), result.citedNumbers());
        String prompt = captured.get();
        assertTrue(prompt.startsWith("问题：原问题\n\n证据：\n"));
        assertTrue(prompt.contains("[1] chunk_id=c source=ref-c\n"));
        assertTrue(prompt.contains("[2] chunk_id=a source=ref-a\n"));
        assertTrue(!prompt.contains("[3]"));
    }

    @Test
    void sourceIdsAreDeduplicatedInCitationAppearanceOrder() {
        Evidence a = ev("a", Stage.DENSE);
        Evidence b = ev("b", Stage.LINEAR);
        GroundedAnswerService.AnswerResult result =
                GroundedAnswerService.validate("先引用 [2]，再引用 [1]，再引用 [2]。", List.of(a, b), 2);
        assertEquals(List.of("b", "a"), result.sourceIds());
        assertEquals(List.of(2, 1, 2), result.citedNumbers());
    }

    @Test
    void duplicateSourceIdsAcrossDifferentNumbersAreDeduped() {
        Evidence first = TestSupport.evidence("d:1", "one", "shared", "ref-1", Stage.DENSE);
        Evidence second = TestSupport.evidence("d:2", "two", "shared", "ref-2", Stage.DENSE);
        GroundedAnswerService.AnswerResult result =
                GroundedAnswerService.validate("答案 [2][1]。", List.of(first, second), 2);
        assertEquals(List.of("shared"), result.sourceIds());
        assertEquals(List.of(2, 1), result.citedNumbers());
    }

    @Test
    void rejectsMissingCitations() {
        Evidence a = ev("a", Stage.DENSE);
        AnswerException error = assertThrows(
                AnswerException.class, () -> GroundedAnswerService.validate("没有引用的回答。", List.of(a), 1));
        assertEquals("ANSWER_NO_CITATIONS", error.code());
    }

    @Test
    void rejectsZeroCitationEvenWhenMixedWithValidOnes() {
        Evidence a = ev("a", Stage.DENSE);
        Evidence b = ev("b", Stage.LINEAR);
        for (String raw : List.of("答案 [0]", "答案 [1][0]", "答案 [0][2]")) {
            AnswerException error = assertThrows(
                    AnswerException.class, () -> GroundedAnswerService.validate(raw, List.of(a, b), 2), raw);
            assertEquals("ANSWER_CITATION_ZERO", error.code(), raw);
        }
    }

    @Test
    void rejectsOutOfRangeAndAbsurdNumbers() {
        Evidence a = ev("a", Stage.DENSE);
        Evidence b = ev("b", Stage.LINEAR);
        for (String raw : List.of("答案 [3]", "答案 [1][3]", "答案 [999999999999999999999]", "答案 [10]")) {
            AnswerException error = assertThrows(
                    AnswerException.class, () -> GroundedAnswerService.validate(raw, List.of(a, b), 2), raw);
            assertEquals("ANSWER_CITATION_OUT_OF_RANGE", error.code(), raw);
        }
    }

    @Test
    void onlyItemsActuallyShownToModelMayBeCited() {
        List<Evidence> items = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            items.add(new Evidence(
                    "d:" + i, "x".repeat(20000), "s" + i, "ref-" + i, Stage.DENSE, null));
        }
        // Context budget 120000 / per-item 12000 => only 10 items are shown.
        AnswerException error = assertThrows(
                AnswerException.class, () -> GroundedAnswerService.validate("答案 [11]", items, 10));
        assertEquals("ANSWER_CITATION_OUT_OF_RANGE", error.code());
        GroundedAnswerService.AnswerResult ok =
                GroundedAnswerService.validate("答案 [10]", items, 10);
        assertEquals(List.of("s9"), ok.sourceIds());
    }

    @Test
    void rejectsEmptyAnswerAndMapsGatewayErrors() {
        Evidence a = ev("a", Stage.DENSE);
        assertEquals("ANSWER_EMPTY", assertThrows(
                AnswerException.class, () -> GroundedAnswerService.validate("   ", List.of(a), 1)).code());

        GroundedAnswerService timeout = new GroundedAnswerService(prompt -> {
            throw new ModelInvocationException("MODEL_TIMEOUT", "模型调用超时");
        });
        assertEquals("ANSWER_TIMEOUT", assertThrows(AnswerException.class, () -> timeout.answer("q", List.of(a))).code());

        GroundedAnswerService failed = new GroundedAnswerService(prompt -> {
            throw new RuntimeException("boom at C:\\Users\\private\\x");
        });
        AnswerException error = assertThrows(AnswerException.class, () -> failed.answer("q", List.of(a)));
        assertEquals("ANSWER_CALL_FAILED", error.code());
        assertTrue(!error.getMessage().contains("C:\\Users"));
    }
}