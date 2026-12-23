package com.agentic.rag.demo;

import com.agentic.rag.model.AnswerGateway;

/** Fixed Answer responses for demo mode, returned as raw model-like text. */
public class DemoAnswerGateway implements AnswerGateway {

    @Override
    public String answer(String userPrompt) {
        String query = extractQuery(userPrompt);
        return switch (DemoScenario.fromQuery(query)) {
            case STAGE_ONE -> "【模拟数据】蓝鲸是现存体型最大的动物。[1]";
            case STAGE_TWO -> "【模拟数据】《月光奏鸣曲》的作曲家是路德维希·范·贝多芬。[1]";
            case INVALID_CITATION -> "【模拟数据】答案引用无效编号。[0]";
            default -> "【模拟数据】乔治五世出生于 1865 年，并批准了 1925 年生日授勋名单。[1][2]";
        };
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
}