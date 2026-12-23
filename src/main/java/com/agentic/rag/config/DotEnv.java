package com.agentic.rag.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.SpringApplication;

/**
 * Minimal .env loader. Values loaded from the project-local .env become Spring default
 * properties, so the precedence is:
 * command-line arguments / Spring properties &gt; OS environment variables &gt; .env file &gt; built-in defaults.
 */
public final class DotEnv {

    private DotEnv() {}

    public static Path defaultEnvFile(String[] args) {
        String configured = firstNonBlank(
                argValue(args, "--rag.env-file"),
                System.getProperty("RAG_ENV_FILE"),
                System.getenv("RAG_ENV_FILE"));
        if (configured != null) {
            return Path.of(configured).toAbsolutePath();
        }
        return Path.of(System.getProperty("user.dir", ".")).toAbsolutePath().resolve(".env");
    }

    public static Map<String, String> parse(Path file) {
        Map<String, String> result = new LinkedHashMap<>();
        if (file == null || !Files.isRegularFile(file)) {
            return result;
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return result;
        }
        for (String rawLine : lines) {
            String line = rawLine;
            if (!line.isEmpty() && line.charAt(0) == '\uFEFF') {
                line = line.substring(1);
            }
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.startsWith("export ")) {
                line = line.substring("export ".length()).trim();
            }
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq).trim();
            String value = line.substring(eq + 1).trim();
            if (value.length() >= 2) {
                char first = value.charAt(0);
                char last = value.charAt(value.length() - 1);
                if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                    value = value.substring(1, value.length() - 1);
                }
            }
            if (!key.isEmpty()) {
                result.put(key, value);
            }
        }
        return result;
    }

    public static void applyTo(SpringApplication application, String[] args) {
        Path file = defaultEnvFile(args);
        Map<String, String> values = parse(file);
        if (!values.isEmpty()) {
            Map<String, Object> defaults = new LinkedHashMap<>();
            defaults.putAll(values);
            application.setDefaultProperties(defaults);
        }
    }

    private static String argValue(String[] args, String prefix) {
        if (args == null) {
            return null;
        }
        for (String arg : args) {
            if (arg != null && arg.startsWith(prefix + "=")) {
                return arg.substring(prefix.length() + 1);
            }
        }
        return null;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }
}