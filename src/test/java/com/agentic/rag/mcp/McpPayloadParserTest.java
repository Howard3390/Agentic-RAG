package com.agentic.rag.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.agentic.rag.retrieval.RetrievalException;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class McpPayloadParserTest {

    @Test
    void prefersStructuredContent() {
        CallToolResult result = new CallToolResult(
                List.of(new TextContent("ignored or mirrored text")),
                false,
                Map.of("status", "success", "value", 42),
                Map.of());
        Map<String, Object> payload = McpPayloadParser.parse(result);
        assertEquals("success", payload.get("status"));
        assertEquals(42, payload.get("value"));
    }

    @Test
    void fallsBackToSingleTextBlockJsonObject() {
        String json = "{\n  \"status\": \"success\",\n  \"data\": {\"chunks\": []}\n}";
        CallToolResult result = new CallToolResult(List.of(new TextContent(json)), false);
        Map<String, Object> payload = McpPayloadParser.parse(result);
        assertEquals("success", payload.get("status"));
        assertTrue(payload.get("data") instanceof Map<?, ?>);
    }

    @Test
    void rejectsIsErrorWithSanitizedMessage() {
        CallToolResult result = new CallToolResult(
                List.of(new TextContent(
                        "tool failed at C:\\Users\\private\\x.py key=sk-abcdef123456\nTraceback (most recent call last):\nFile \"C:\\\\x.py\", line 1")),
                true);
        RetrievalException error = assertThrows(RetrievalException.class, () -> McpPayloadParser.parse(result));
        assertEquals("MCP_TOOL_ERROR", error.code());
        assertTrue(!error.getMessage().contains("C:\\Users"));
        assertTrue(!error.getMessage().contains("sk-abcdef"));
        assertTrue(!error.getMessage().contains("Traceback"));
    }

    @Test
    void rejectsInvalidJsonMultipleBlocksOrMissingPayload() {
        RetrievalException invalid = assertThrows(RetrievalException.class, () -> McpPayloadParser.parse(
                new CallToolResult(List.of(new TextContent("not json")), false)));
        assertEquals("MCP_INVALID_PAYLOAD", invalid.code());

        RetrievalException multi = assertThrows(RetrievalException.class, () -> McpPayloadParser.parse(
                new CallToolResult(List.of(new TextContent("{\"a\":1}"), new TextContent("{\"b\":2}")), false)));
        assertEquals("MCP_NO_STRUCTURED_DATA", multi.code());

        RetrievalException array = assertThrows(RetrievalException.class, () -> McpPayloadParser.parse(
                new CallToolResult(List.of(new TextContent("[1,2]")), false)));
        assertEquals("MCP_NO_STRUCTURED_DATA", array.code());

        RetrievalException empty = assertThrows(RetrievalException.class, () -> McpPayloadParser.parse(
                new CallToolResult(List.of(), false)));
        assertEquals("MCP_NO_STRUCTURED_DATA", empty.code());
    }

    @Test
    void nonMapStructuredContentFallsBackToText() {
        CallToolResult result = new CallToolResult(
                List.of(new TextContent("{\"status\":\"success\"}")), false, "not a map", Map.of());
        Map<String, Object> payload = McpPayloadParser.parse(result);
        assertEquals("success", payload.get("status"));
    }
}