package com.agentic.rag.mcp;

import java.util.Map;

/** Invokes one MCP stdio tool call and returns the parsed JSON payload object. */
@FunctionalInterface
public interface McpToolInvoker {

    Map<String, Object> invoke(McpInvocation invocation);
}