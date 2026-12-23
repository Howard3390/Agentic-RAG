package com.agentic.rag.mcp;

import com.agentic.rag.retrieval.RetrievalException;
import com.agentic.rag.util.ErrorSanitizer;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Extracts the tool payload from an MCP {@code CallToolResult}: first check {@code isError},
 * prefer {@code structuredContent}, otherwise accept a JSON object in the single text block.
 */
public final class McpPayloadParser {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private McpPayloadParser() {}

    public static Map<String, Object> parse(McpSchema.CallToolResult result) {
        if (result == null) {
            throw new RetrievalException("MCP_NO_STRUCTURED_DATA", "检索工具未返回结构化数据");
        }
        if (Boolean.TRUE.equals(result.isError())) {
            String message = joinTextBlocks(result.content());
            String sanitized = ErrorSanitizer.sanitize(message);
            if (sanitized.isEmpty()) {
                sanitized = "检索工具返回错误";
            }
            throw new RetrievalException("MCP_TOOL_ERROR", sanitized);
        }
        Object structured = result.structuredContent();
        if (structured instanceof Map<?, ?> map) {
            Map<String, Object> payload = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                payload.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return payload;
        }
        List<String> texts = textBlocks(result.content());
        if (texts.size() == 1) {
            try {
                Object parsed = MAPPER.readValue(texts.get(0), Object.class);
                if (parsed instanceof Map<?, ?> map) {
                    Map<String, Object> payload = new LinkedHashMap<>();
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        payload.put(String.valueOf(entry.getKey()), entry.getValue());
                    }
                    return payload;
                }
            } catch (JsonProcessingException e) {
                throw new RetrievalException("MCP_INVALID_PAYLOAD", "检索工具返回了无效的 JSON");
            }
        }
        if (texts.isEmpty()) {
            throw new RetrievalException("MCP_NO_STRUCTURED_DATA", "检索工具未返回结构化数据");
        }
        throw new RetrievalException("MCP_NO_STRUCTURED_DATA", "检索工具未返回唯一的 JSON 文本块");
    }

    private static List<String> textBlocks(List<McpSchema.Content> content) {
        List<String> texts = new ArrayList<>();
        if (content == null) {
            return texts;
        }
        for (McpSchema.Content block : content) {
            if (block instanceof McpSchema.TextContent textContent) {
                texts.add(textContent.text());
            }
        }
        return texts;
    }

    private static String joinTextBlocks(List<McpSchema.Content> content) {
        return String.join(" ", textBlocks(content)).trim();
    }
}