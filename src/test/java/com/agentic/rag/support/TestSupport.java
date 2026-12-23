package com.agentic.rag.support;

import com.agentic.rag.config.DatasetCatalog;
import com.agentic.rag.domain.Evidence;
import com.agentic.rag.domain.Stage;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class TestSupport {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private TestSupport() {}

    public static Evidence evidence(
            String evidenceId, String content, String sourceId, String sourceRef, Stage stage) {
        return new Evidence(evidenceId, content, sourceId, sourceRef, stage, null);
    }

    public static DatasetCatalog.DatasetEntry dataset() {
        return DatasetCatalog.require("hotpotqa");
    }

    public static String judgeJson(
            boolean sufficient, String reason, List<String> missingInfo, List<Integer> supportingIds) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("sufficient", sufficient);
        map.put("reason", reason);
        map.put("missing_info", missingInfo == null ? List.of() : missingInfo);
        map.put("supporting_ids", supportingIds == null ? List.of() : supportingIds);
        try {
            return MAPPER.writeValueAsString(map);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Extracts the question text from a Judge/Answer user prompt. */
    public static String queryFromPrompt(String prompt) {
        String marker = "问题：";
        int start = prompt.indexOf(marker);
        if (start < 0) {
            return "";
        }
        String rest = prompt.substring(start + marker.length());
        int end = rest.indexOf("\n\n证据：");
        return end >= 0 ? rest.substring(0, end) : rest;
    }
}