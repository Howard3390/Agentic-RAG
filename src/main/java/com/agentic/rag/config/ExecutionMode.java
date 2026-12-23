package com.agentic.rag.config;

/** demo = local fixed retrievers + model responses; live = real AgentScope model + MCP tools. */
public enum ExecutionMode {
    DEMO("demo"),
    LIVE("live");

    private final String value;

    ExecutionMode(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }
}