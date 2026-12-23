package com.agentic.rag.retrieval;

import com.agentic.rag.config.RagProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** Shared helpers for the MCP-backed retrievers (config checks and script resolution). */
final class RetrieverSupport {

    private RetrieverSupport() {}

    static String scriptPath(RagProperties.Mcp mcp, String override, String defaultFileName, String label) {
        String configured = override != null && !override.isBlank() ? override.trim() : null;
        Path script;
        if (configured != null) {
            script = Path.of(configured).toAbsolutePath().normalize();
        } else {
            Path scriptsDir = mcp.getScriptsDir() == null || mcp.getScriptsDir().isBlank()
                    ? Path.of(System.getProperty("user.dir", ".")).toAbsolutePath().resolve("mcp_servers")
                    : Path.of(mcp.getScriptsDir().trim()).toAbsolutePath().normalize();
            script = scriptsDir.resolve(defaultFileName).normalize();
        }
        if (!Files.isRegularFile(script)) {
            throw new RetrievalException("RETRIEVAL_CONFIG_MISSING", label + " 检索脚本不存在：" + defaultFileName);
        }
        return script.toString();
    }

    static String requireText(String value, String label, String item) {
        if (value == null || value.isBlank()) {
            throw new RetrievalException("RETRIEVAL_CONFIG_MISSING", label + " 检索缺少配置：" + item);
        }
        return value.trim();
    }

    static String requireExecutable(String value, String label, String item) {
        String text = requireText(value, label, item);
        if (text.contains("/") || text.contains("\\")) {
            Path path;
            try {
                path = Path.of(text);
            } catch (RuntimeException e) {
                throw new RetrievalException("RETRIEVAL_CONFIG_MISSING", label + " 检索缺少配置：" + item);
            }
            if (!Files.isRegularFile(path)) {
                throw new RetrievalException("RETRIEVAL_CONFIG_MISSING", label + " 检索缺少配置：" + item + "（可执行文件不存在）");
            }
        }
        return text;
    }

    static String requireQuery(String query) {
        if (query == null || query.isBlank()) {
            throw new RetrievalException("INVALID_QUERY", "query 不能为空");
        }
        return query;
    }

    static Map<String, String> basePythonEnv() {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("PYTHONIOENCODING", "utf-8");
        env.put("PYTHONUTF8", "1");
        return env;
    }

    static String absoluteIfPresent(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return Path.of(value.trim()).toAbsolutePath().normalize().toString();
    }
}