package com.agentic.rag.model;

import com.agentic.rag.domain.Evidence;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds the numbered evidence context sent to the Judge / Answer models.
 *
 * <p>Format: {@code [1] chunk_id=… source=…\n<content>} entries separated by blank lines.
 * Each item is capped at {@value #MAX_ITEM_CHARS} characters and the whole context at
 * {@value #MAX_TOTAL_CHARS} characters. The returned {@code shownCount} records how many items
 * were actually included so citation validation only accepts items the model really saw.
 */
public final class EvidenceContext {

    public static final int MAX_ITEM_CHARS = 12000;
    public static final int MAX_TOTAL_CHARS = 120000;

    private EvidenceContext() {}

    public record Rendered(String text, int shownCount) {}

    public static Rendered render(List<Evidence> evidence) {
        return render(evidence, MAX_TOTAL_CHARS, MAX_ITEM_CHARS);
    }

    public static Rendered render(List<Evidence> evidence, int maxChars, int maxItemChars) {
        if (evidence == null || evidence.isEmpty()) {
            return new Rendered("", 0);
        }
        List<String> parts = new ArrayList<>();
        int remaining = maxChars;
        int shown = 0;
        int number = 0;
        for (Evidence item : evidence) {
            number++;
            String prefix =
                    "[" + number + "] chunk_id=" + nullToEmpty(item.sourceId())
                            + " source=" + nullToEmpty(item.sourceRef()) + "\n";
            int available = Math.min(maxItemChars, remaining - prefix.length());
            if (available <= 0) {
                break;
            }
            String content = item.content() == null ? "" : item.content();
            String text = content.length() > available ? content.substring(0, available) : content;
            parts.add(prefix + text);
            remaining -= prefix.length() + text.length();
            shown++;
        }
        return new Rendered(String.join("\n\n", parts), shown);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}