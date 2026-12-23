package com.agentic.rag.demo;

import com.agentic.rag.model.JudgeGateway;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Fixed Judge responses for demo mode, returned as raw model-like JSON text. */
public class DemoJudgeGateway implements JudgeGateway {

    private static final Pattern EVIDENCE_HEADER = Pattern.compile("(?m)^\\[(\\d+)] chunk_id=");

    @Override
    public String judge(String userPrompt) {
        String query = extractQuery(userPrompt);
        DemoScenario scenario = DemoScenario.fromQuery(query);
        int shown = countEvidence(userPrompt);
        return switch (scenario) {
            case STAGE_ONE ->
                    json(true, "证据直接回答了问题", "[]", shown >= 1 ? "[1]" : "[]");
            case STAGE_TWO -> {
                if (userPrompt.contains("贝多芬")) {
                    int id = shown >= 2 ? 2 : 1;
                    yield json(true, "LinearRAG 证据给出了作曲家姓名，与已有证据形成完整关联", "[]", "[" + id + "]");
                }
                yield json(false, "现有证据只提到作品，缺少作曲家姓名", "[\"《月光奏鸣曲》的作曲家姓名\"]", "[]");
            }
            case INSUFFICIENT ->
                    json(false, "现有片段未包含回答所需的关键事实", "[\"关键事实证据\"]", "[]");
            case INVALID_CITATION ->
                    json(true, "证据直接回答了问题", "[]", shown >= 1 ? "[1]" : "[]");
            case DEPENDENCY_FAILURE -> "这不是一个合法的 JSON 响应";
            case DEFAULT -> {
                if (userPrompt.contains("LightRAG local 证据")) {
                    String ids = shown >= 3 ? "[1,3]" : "[1]";
                    yield json(true, "LightRAG 证据补充了出生年份，与证据池中的材料形成完整关联", "[]", ids);
                }
                if (userPrompt.contains("乔治五世出生于")) {
                    yield json(
                            false,
                            "生平资料给出了出生年份，但缺少与授勋名单的直接关联证据",
                            "[\"授勋名单与出生年份之间的直接关联证据\"]",
                            "[]");
                }
                yield json(false, "现有证据只提到授勋名单，缺少国王的出生年份", "[\"国王乔治五世的出生年份\"]", "[]");
            }
        };
    }

    private static String json(boolean sufficient, String reason, String missingJson, String idsJson) {
        return "{\"sufficient\":" + sufficient
                + ",\"reason\":\"" + reason
                + "\",\"missing_info\":" + missingJson
                + ",\"supporting_ids\":" + idsJson + "}";
    }

    private static String extractQuery(String prompt) {
        if (prompt == null) {
            return "";
        }
        String marker = "问题：";
        int start = prompt.indexOf(marker);
        if (start < 0) {
            return prompt;
        }
        String rest = prompt.substring(start + marker.length());
        int end = rest.indexOf("\n\n证据：");
        return end >= 0 ? rest.substring(0, end) : rest;
    }

    private static int countEvidence(String prompt) {
        if (prompt == null) {
            return 0;
        }
        Matcher matcher = EVIDENCE_HEADER.matcher(prompt);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }
}