package com.agentic.rag.demo;

/** Deterministic demo fixtures keyed by query keywords. All demo output is simulated data. */
public enum DemoScenario {
    STAGE_ONE,
    STAGE_TWO,
    INSUFFICIENT,
    DEPENDENCY_FAILURE,
    INVALID_CITATION,
    DEFAULT;

    public static DemoScenario fromQuery(String query) {
        if (query == null) {
            return DEFAULT;
        }
        if (query.contains("引用错误")) {
            return INVALID_CITATION;
        }
        if (query.contains("第一阶段")) {
            return STAGE_ONE;
        }
        if (query.contains("第二阶段")) {
            return STAGE_TWO;
        }
        if (query.contains("不足")) {
            return INSUFFICIENT;
        }
        if (query.contains("故障")) {
            return DEPENDENCY_FAILURE;
        }
        return DEFAULT;
    }
}