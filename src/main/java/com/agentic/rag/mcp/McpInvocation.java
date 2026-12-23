package com.agentic.rag.mcp;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * A fully-resolved stdio MCP tool call: configured executable + script are passed as separate
 * arguments (safe for paths with spaces), and arguments contain only the fixed tool name and
 * structured parameters.
 */
public record McpInvocation(
        String clientName,
        String command,
        List<String> args,
        Map<String, String> env,
        String toolName,
        Map<String, Object> arguments,
        Duration timeout) {}