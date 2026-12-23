package com.agentic.rag.workflow;

import com.agentic.rag.domain.Evidence;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Faithful Java port of the old Python {@code compress_evidence}: keep short, exact excerpts
 * from the most query-relevant retrieved passages. Chinese word segmentation improvements are
 * intentionally left for later.
 */
public final class EvidenceCompressor {

    public static final int DEFAULT_MAX_ITEMS = 4;
    public static final int BEFORE_CHARS = 200;
    public static final int MAX_EXCERPT_CHARS = 1600;

    private static final Set<String> STOPWORDS =
            Set.of(
                    "what", "which", "where", "when", "who", "whose", "with", "from", "that", "this",
                    "were", "was", "are", "the", "and", "for", "year");

    /** Python's {@code re.findall(r"\w+", query)} is Unicode-aware by default. */
    private static final Pattern WORD = Pattern.compile("\\w+", Pattern.UNICODE_CHARACTER_CLASS);

    private EvidenceCompressor() {}

    public static List<Evidence> compress(String query, List<Evidence> evidence) {
        return compress(query, evidence, DEFAULT_MAX_ITEMS);
    }

    public static List<Evidence> compress(String query, List<Evidence> evidence, int maxItems) {
        if (evidence == null || evidence.isEmpty() || maxItems <= 0) {
            return List.of();
        }
        List<String> terms = terms(query);
        List<Ranked> ranked = new ArrayList<>();
        for (int position = 0; position < evidence.size(); position++) {
            Evidence item = evidence.get(position);
            String content = item.content() == null ? "" : item.content();
            String lowered = content.toLowerCase(Locale.ROOT);
            List<String> hits = new ArrayList<>();
            for (String term : terms) {
                if (lowered.contains(term)) {
                    hits.add(term);
                }
            }
            if (hits.isEmpty()) {
                continue;
            }
            int score = 0;
            for (String hit : hits) {
                score += isDigits(hit) ? 3 : 1;
            }
            int first = Integer.MAX_VALUE;
            for (String hit : hits) {
                int index = lowered.indexOf(hit);
                if (index >= 0 && index < first) {
                    first = index;
                }
            }
            int start = Math.max(0, first - BEFORE_CHARS);
            int end = Math.min(content.length(), start + MAX_EXCERPT_CHARS);
            String excerpt = start >= content.length() ? "" : content.substring(start, end);
            ranked.add(new Ranked(score, position, item.withContent(excerpt)));
        }
        ranked.sort(
                Comparator.comparingInt(Ranked::score)
                        .reversed()
                        .thenComparingInt(Ranked::position));
        List<Evidence> result = new ArrayList<>();
        for (Ranked row : ranked) {
            if (result.size() >= maxItems) {
                break;
            }
            result.add(row.item());
        }
        return result;
    }

    static List<String> terms(String query) {
        List<String> terms = new ArrayList<>();
        if (query == null) {
            return terms;
        }
        Matcher matcher = WORD.matcher(query);
        while (matcher.find()) {
            String word = matcher.group();
            String lower = word.toLowerCase(Locale.ROOT);
            if (word.codePointCount(0, word.length()) >= 3 && !STOPWORDS.contains(lower)) {
                terms.add(lower);
            }
        }
        return terms;
    }

    /** Mirrors Python {@code str.isdigit()} for the word tokens produced by {@code \w+}. */
    private static boolean isDigits(String word) {
        if (word.isEmpty()) {
            return false;
        }
        return word.codePoints().allMatch(Character::isDigit);
    }

    private record Ranked(int score, int position, Evidence item) {}
}