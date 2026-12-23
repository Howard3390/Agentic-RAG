package com.agentic.rag.domain;

import com.fasterxml.jackson.annotation.JsonValue;

/** Fixed retrieval cascade order: dense -> linear -> light. */
public enum Stage {
    DENSE("dense", "Dense Retrieval", "lightrag_dense"),
    LINEAR("linear", "LinearRAG", "linearrag"),
    LIGHT("light", "LightRAG local", "lightrag_local");

    private final String value;
    private final String displayName;
    private final String toolName;

    Stage(String value, String displayName, String toolName) {
        this.value = value;
        this.displayName = displayName;
        this.toolName = toolName;
    }

    @JsonValue
    public String value() {
        return value;
    }

    public String displayName() {
        return displayName;
    }

    /** Logical tool name recorded in stage history (matches the old graph.py history format). */
    public String toolName() {
        return toolName;
    }

    public Stage next() {
        return switch (this) {
            case DENSE -> LINEAR;
            case LINEAR -> LIGHT;
            case LIGHT -> null;
        };
    }

    public static Stage fromApi(String value) {
        if (value != null) {
            for (Stage stage : values()) {
                if (stage.value.equals(value)) {
                    return stage;
                }
            }
        }
        throw new IllegalArgumentException("Unknown stage: " + value);
    }

    public static boolean isValidApiValue(String value) {
        if (value == null) {
            return false;
        }
        for (Stage stage : values()) {
            if (stage.value.equals(value)) {
                return true;
            }
        }
        return false;
    }
}