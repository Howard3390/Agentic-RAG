package com.agentic.rag.workflow;

import com.agentic.rag.domain.Evidence;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Per-request evidence working memory ordered by insertion, de-duplicated by evidenceId. */
public final class EvidencePool {

    private final Map<String, Evidence> items = new LinkedHashMap<>();

    public synchronized boolean addIfAbsent(Evidence evidence) {
        if (evidence == null || evidence.evidenceId() == null) {
            return false;
        }
        if (items.containsKey(evidence.evidenceId())) {
            return false;
        }
        items.put(evidence.evidenceId(), evidence);
        return true;
    }

    public synchronized boolean contains(String evidenceId) {
        return items.containsKey(evidenceId);
    }

    public synchronized List<Evidence> items() {
        return List.copyOf(items.values());
    }

    public synchronized int size() {
        return items.size();
    }
}