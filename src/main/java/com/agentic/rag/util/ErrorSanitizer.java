package com.agentic.rag.util;

import java.util.regex.Pattern;

/**
 * Removes secrets, absolute private paths and raw stack traces from messages that may be
 * shown to the browser. Full details stay out of responses; only a bounded, sanitized
 * summary is kept.
 */
public final class ErrorSanitizer {

    private static final int MAX_LENGTH = 240;

    private static final Pattern WINDOWS_PATH =
            Pattern.compile("[A-Za-z]:[\\\\/][^\\s\"'<>|]+");
    private static final Pattern UNIX_HOME_PATH =
            Pattern.compile("(?<![\\w])/(?:home|Users|root|tmp|var|opt|etc|mnt|srv|data)/[^\\s\"'<>]+");
    private static final Pattern SECRET_KEY =
            Pattern.compile("(?i)(sk-[A-Za-z0-9_\\-]{6,}|Bearer\\s+[A-Za-z0-9._\\-]+)");
    private static final Pattern SECRET_PARAM =
            Pattern.compile("(?i)(api[_-]?key|access[_-]?token|token|secret|password)\\s*[=:]\\s*[^\\s,;&\"']+");
    private static final Pattern FILE_LINE =
            Pattern.compile("(?m)^\\s*File \"[^\"]*\", line \\d+.*$");
    private static final Pattern TRACEBACK =
            Pattern.compile("(?s)Traceback \\(most recent call last\\).*");

    private ErrorSanitizer() {}

    public static String sanitize(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw;
        text = TRACEBACK.matcher(text).replaceAll("");
        text = FILE_LINE.matcher(text).replaceAll("");
        text = SECRET_KEY.matcher(text).replaceAll("<redacted>");
        text = SECRET_PARAM.matcher(text).replaceAll("$1=<redacted>");
        text = WINDOWS_PATH.matcher(text).replaceAll("<path>");
        text = UNIX_HOME_PATH.matcher(text).replaceAll("<path>");
        text = text.replaceAll("[\\r\\n\\t]+", " ").replaceAll("\\s{2,}", " ").trim();
        if (text.length() > MAX_LENGTH) {
            text = text.substring(0, MAX_LENGTH) + "…";
        }
        return text;
    }
}