package com.agentic.rag.workflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.agentic.rag.domain.Evidence;
import com.agentic.rag.domain.Stage;
import com.agentic.rag.support.TestSupport;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class EvidenceCompressorTest {

    @Test
    void digitHitsScoreThreeAndOthersScoreOne() {
        Evidence alpha = TestSupport.evidence("d:a", "alpha content", "a", "ref-a", Stage.DENSE);
        Evidence number = TestSupport.evidence("d:b", "mentions 1925 here", "b", "ref-b", Stage.DENSE);
        List<Evidence> result = EvidenceCompressor.compress("1925 alpha", List.of(alpha, number));
        assertEquals(2, result.size());
        assertEquals("d:b", result.get(0).evidenceId());
        assertEquals("d:a", result.get(1).evidenceId());
    }

    @Test
    void tiesKeepOriginalOrderAndZeroHitsAreIgnored() {
        Evidence none = TestSupport.evidence("d:none", "unrelated text", "n", "ref-n", Stage.DENSE);
        Evidence first = TestSupport.evidence("d:1", "needle one", "1", "ref-1", Stage.DENSE);
        Evidence second = TestSupport.evidence("d:2", "another needle", "2", "ref-2", Stage.DENSE);
        Evidence third = TestSupport.evidence("d:3", "needle again", "3", "ref-3", Stage.DENSE);
        Evidence fourth = TestSupport.evidence("d:4", "needle four", "4", "ref-4", Stage.DENSE);
        Evidence fifth = TestSupport.evidence("d:5", "needle five", "5", "ref-5", Stage.DENSE);
        List<Evidence> result =
                EvidenceCompressor.compress("needle", List.of(none, first, second, third, fourth, fifth));
        assertEquals(4, result.size(), "max 4 items per stage");
        assertEquals(List.of("d:1", "d:2", "d:3", "d:4"), result.stream().map(Evidence::evidenceId).toList());
    }

    @Test
    void stopwordsShortWordsAndCaseInsensitiveTokenization() {
        assertEquals(List.of(), EvidenceCompressor.terms("the and year what ab"));
        assertEquals(List.of("needle", "1925"), EvidenceCompressor.terms("Needle WHAT 1925"));
        // Chinese text is tokenized as one \w+ run, matching Python's default Unicode regex.
        assertEquals(List.of("演示跨文档问题"), EvidenceCompressor.terms("演示跨文档问题"));
    }

    @Test
    void excerptStartsAtMost200CharsBeforeFirstHitAndCapsAt1600() {
        String prefix = "x".repeat(500);
        String content = prefix + "needle" + "y".repeat(4000);
        Evidence item = TestSupport.evidence("d:long", content, "long", "ref-long", Stage.DENSE);
        List<Evidence> result = EvidenceCompressor.compress("needle", List.of(item));
        assertEquals(1, result.size());
        Evidence excerpt = result.get(0);
        assertEquals(content.substring(300, 300 + 1600), excerpt.content());
        assertEquals(1600, excerpt.content().length());
        assertTrue(excerpt.content().startsWith("x".repeat(200) + "needle"));
        // Source and stage are preserved on the compressed copy.
        assertEquals("long", excerpt.sourceId());
        assertEquals("ref-long", excerpt.sourceRef());
        assertEquals("d:long", excerpt.evidenceId());
        assertEquals(Stage.DENSE, excerpt.retrievalStage());
    }

    @Test
    void hitNearStartUsesBeginOfContent() {
        Evidence item = TestSupport.evidence("d:short", "needle at start " + "z".repeat(50), "s", "ref", Stage.LINEAR);
        List<Evidence> result = EvidenceCompressor.compress("needle", List.of(item));
        assertEquals(1, result.size());
        assertEquals(item.content(), result.get(0).content());
    }

    @Test
    void chineseQueryTermMatchesSubstring() {
        Evidence item = TestSupport.evidence(
                "d:c", "【模拟数据】这是演示跨文档问题的背景材料。", "c", "ref-c", Stage.DENSE);
        List<Evidence> result = EvidenceCompressor.compress("演示跨文档问题", List.of(item));
        assertEquals(1, result.size());
        assertEquals(item.content(), result.get(0).content());
    }

    @Test
    void noTermsOrEmptyEvidenceProducesEmptyResult() {
        Evidence item = TestSupport.evidence("d:1", "content", "1", "ref", Stage.DENSE);
        assertTrue(EvidenceCompressor.compress("the and", List.of(item)).isEmpty());
        assertTrue(EvidenceCompressor.compress("needle", List.of()).isEmpty());
        List<Evidence> result = EvidenceCompressor.compress("needle", List.of(item));
        assertTrue(result.isEmpty());
        assertFalse(item.content().isEmpty());
    }

    @Test
    void duplicateTermsFromQueryCountRepeatedly() {
        // Python list comprehension keeps duplicate terms; verify parity.
        Evidence one = TestSupport.evidence("d:a", "alpha", "a", "ref-a", Stage.DENSE);
        Evidence two = TestSupport.evidence("d:b", "alpha alpha", "b", "ref-b", Stage.DENSE);
        List<Evidence> termsSource = new ArrayList<>();
        termsSource.add(one);
        termsSource.add(two);
        List<Evidence> result = EvidenceCompressor.compress("alpha alpha", termsSource);
        assertEquals(List.of("d:a", "d:b"), result.stream().map(Evidence::evidenceId).toList());
        // Both tie at score 4 (two hits each); original order is kept.
    }

    @Test
    void maxItemsParameterIsRespected() {
        List<Evidence> items = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            items.add(TestSupport.evidence("d:" + i, "needle " + i, "" + i, "ref-" + i, Stage.DENSE));
        }
        assertEquals(2, EvidenceCompressor.compress("needle", items, 2).size());
        assertEquals(0, EvidenceCompressor.compress("needle", items, 0).size());
    }
}