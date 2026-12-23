package com.agentic.rag.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.agentic.rag.domain.Evidence;
import com.agentic.rag.domain.JudgeDecision;
import com.agentic.rag.domain.Stage;
import com.agentic.rag.support.TestSupport;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class EvidenceJudgeTest {

    @Test
    void parsesValidDecisionAndPreservesSelectionOrder() {
        JudgeDecision decision = EvidenceJudge.parse(
                "{\"sufficient\":true,\"reason\":\"两条证据形成完整关联\",\"missing_info\":[],\"supporting_ids\":[3,1]}",
                3);
        assertTrue(decision.sufficient());
        assertEquals("两条证据形成完整关联", decision.reason());
        assertEquals(List.of(3, 1), decision.supportingIds());
        assertTrue(decision.missingInfo().isEmpty());
    }

    @Test
    void extractsJsonEmbeddedInSurroundingText() {
        JudgeDecision decision = EvidenceJudge.parse(
                "分析如下：\n```json\n{\"sufficient\": false, \"reason\": \"缺少年份\", \"missing_info\": [\"出生年份\"], \"supporting_ids\": []}\n```",
                2);
        assertFalse(decision.sufficient());
        assertEquals("缺少年份", decision.reason());
        assertEquals(List.of("出生年份"), decision.missingInfo());
        assertTrue(decision.supportingIds().isEmpty());
    }

    @Test
    void sufficientWithoutSupportingIdsIsTreatedAsInsufficient() {
        JudgeDecision decision = EvidenceJudge.parse(
                "{\"sufficient\":true,\"reason\":\"看起来够\",\"missing_info\":[\"出生年份\"],\"supporting_ids\":[]}",
                2);
        assertFalse(decision.sufficient());
        assertTrue(decision.supportingIds().isEmpty());
        assertEquals(List.of("出生年份"), decision.missingInfo());
    }

    @Test
    void rejectsNonBooleanSufficient() {
        for (String raw : List.of(
                "{\"sufficient\":\"true\",\"supporting_ids\":[1]}",
                "{\"sufficient\":1,\"supporting_ids\":[1]}",
                "{\"sufficient\":null,\"supporting_ids\":[1]}",
                "{\"supporting_ids\":[1]}")) {
            JudgeException error = assertThrows(JudgeException.class, () -> EvidenceJudge.parse(raw, 2));
            assertEquals("JUDGE_INVALID_SCHEMA", error.code(), raw);
        }
    }

    @Test
    void rejectsInvalidSupportingIdsTypesAndRanges() {
        String[] invalidIds = {
            "[\"1\"]", "[1.0]", "[1.5]", "[true]", "[0]", "[-1]", "[3]", "[\"a\"]", "1", "[null]"
        };
        for (String ids : invalidIds) {
            String raw = "{\"sufficient\":true,\"supporting_ids\":" + ids + "}";
            JudgeException error = assertThrows(JudgeException.class, () -> EvidenceJudge.parse(raw, 2), raw);
            assertEquals("JUDGE_INVALID_SCHEMA", error.code(), raw);
        }
    }

    @Test
    void rejectsInvalidMissingInfo() {
        for (String missing : List.of("\"出生年份\"", "[1]", "[null]", "[true]", "{}")) {
            String raw = "{\"sufficient\":false,\"missing_info\":" + missing + "}";
            JudgeException error = assertThrows(JudgeException.class, () -> EvidenceJudge.parse(raw, 2));
            assertEquals("JUDGE_INVALID_SCHEMA", error.code(), raw);
        }
    }

    @Test
    void missingOptionalFieldsUseDefaults() {
        JudgeDecision decision = EvidenceJudge.parse("{\"sufficient\":false}", 1);
        assertFalse(decision.sufficient());
        assertEquals("", decision.reason());
        assertTrue(decision.missingInfo().isEmpty());
        assertTrue(decision.supportingIds().isEmpty());
    }

    @Test
    void rejectsInvalidJson() {
        for (String raw : List.of("not json", "", "   ", "{\"sufficient\": true", "{oops}")) {
            JudgeException error = assertThrows(JudgeException.class, () -> EvidenceJudge.parse(raw, 2), raw);
            assertEquals("JUDGE_INVALID_JSON", error.code(), raw);
        }
    }

    @Test
    void judgeBuildsNumberedUserPromptAndValidatesAgainstShownItems() {
        AtomicReference<String> captured = new AtomicReference<>();
        EvidenceJudge judge = new EvidenceJudge(prompt -> {
            captured.set(prompt);
            return "{\"sufficient\":true,\"reason\":\"ok\",\"missing_info\":[],\"supporting_ids\":[2,1]}";
        });
        List<Evidence> ordered = List.of(
                TestSupport.evidence("d:a", "alpha text", "A", "doc-a", Stage.DENSE),
                TestSupport.evidence("l:b", "beta text", "B", "doc-b", Stage.LINEAR));
        JudgeDecision decision = judge.judge("问题原文", ordered);
        assertTrue(decision.sufficient());
        assertEquals(List.of(2, 1), decision.supportingIds());
        String prompt = captured.get();
        assertTrue(prompt.startsWith("问题：问题原文\n\n证据：\n"));
        assertTrue(prompt.contains("[1] chunk_id=A source=doc-a\n"));
        assertTrue(prompt.contains("[2] chunk_id=B source=doc-b\n"));
    }

    @Test
    void judgeRejectsIdsBeyondShownCount() {
        EvidenceJudge judge = new EvidenceJudge(prompt ->
                "{\"sufficient\":true,\"reason\":\"ok\",\"missing_info\":[],\"supporting_ids\":[3]}");
        List<Evidence> ordered = List.of(
                TestSupport.evidence("d:a", "alpha", "A", "doc-a", Stage.DENSE),
                TestSupport.evidence("d:b", "beta", "B", "doc-b", Stage.DENSE));
        JudgeException error = assertThrows(JudgeException.class, () -> judge.judge("q", ordered));
        assertEquals("JUDGE_INVALID_SCHEMA", error.code());
    }

    @Test
    void judgePromptKeepsLongPassageFact() {
        String passage = "background ".repeat(300) + "Joseph Glidden was born January 18, 1813.";
        String context = EvidenceContext.render(List.of(
                        new Evidence("light:chunk:c1", passage, "c1", "hotpotqa/doc-1", Stage.LIGHT, null)))
                .text();
        assertTrue(context.contains("January 18, 1813"));
        // Single item is capped at 12000 chars.
        String huge = "x".repeat(20000);
        EvidenceContext.Rendered rendered = EvidenceContext.render(List.of(
                new Evidence("light:chunk:c2", huge, "c2", "hotpotqa/doc-2", Stage.LIGHT, null)));
        assertEquals(EvidenceContext.MAX_ITEM_CHARS, rendered.text().length() - "[1] chunk_id=c2 source=hotpotqa/doc-2\n".length());
    }

    @Test
    void judgeMapsGatewayFailuresToJudgeErrorCodes() {
        Evidence evidence = TestSupport.evidence("d:a", "text", "A", "doc-a", Stage.DENSE);
        EvidenceJudge timeoutJudge = new EvidenceJudge(prompt -> {
            throw new ModelInvocationException("MODEL_TIMEOUT", "模型调用超时");
        });
        assertEquals("JUDGE_TIMEOUT", assertThrows(JudgeException.class, () -> timeoutJudge.judge("q", List.of(evidence))).code());

        EvidenceJudge errorJudge = new EvidenceJudge(prompt -> {
            throw new ModelInvocationException("MODEL_CALL_FAILED", "模型调用失败");
        });
        assertEquals("JUDGE_CALL_FAILED", assertThrows(JudgeException.class, () -> errorJudge.judge("q", List.of(evidence))).code());
    }

    @Test
    void totalBudgetDropsItemsBeyond120000Chars() {
        List<Evidence> items = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            items.add(new Evidence(
                    "d:" + i, "x".repeat(20000), "s" + i, "ref-" + i, Stage.DENSE, null));
        }
        EvidenceContext.Rendered rendered = EvidenceContext.render(items);
        assertEquals(10, rendered.shownCount());
        // Budget counts item bodies/prefixes; separators between parts add a small fixed overhead.
        assertTrue(rendered.text().length() <= EvidenceContext.MAX_TOTAL_CHARS + 2 * 11);
        assertTrue(rendered.text().contains("[10] chunk_id=s9"));
        assertFalse(rendered.text().contains("[11] chunk_id=s10"));
    }
}