package com.agentic.rag.config;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Fixed dataset mapping from the old streamlit_app.py. API requests may only reference these
 * values; scripts, commands and file paths are never accepted from requests.
 */
public final class DatasetCatalog {

    public static final String DEFAULT_DATASET = "hotpotqa";

    public record DatasetEntry(
            String apiName, String lightragDir, String linearName, String displayName) {}

    private static final Map<String, DatasetEntry> ENTRIES;

    static {
        Map<String, DatasetEntry> entries = new LinkedHashMap<>();
        entries.put(
                "hotpotqa",
                new DatasetEntry("hotpotqa", "hotpotqa", "hotpotqa", "HotpotQA"));
        entries.put(
                "2wikimultihopqa",
                new DatasetEntry(
                        "2wikimultihopqa", "2wikimultihopqa", "2wikimultihop", "2WikiMultiHopQA"));
        entries.put("musique", new DatasetEntry("musique", "musique", "musique", "MuSiQue"));
        ENTRIES = Collections.unmodifiableMap(entries);
    }

    private DatasetCatalog() {}

    public static Optional<DatasetEntry> find(String apiName) {
        if (apiName == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(ENTRIES.get(apiName));
    }

    public static DatasetEntry require(String apiName) {
        return find(apiName)
                .orElseThrow(() -> new IllegalArgumentException("Unsupported dataset: " + apiName));
    }

    public static Collection<DatasetEntry> all() {
        return ENTRIES.values();
    }
}