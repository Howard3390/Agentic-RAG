package com.agentic.rag.util;

/** Creates bounded evidence excerpts for API responses. */
public final class Excerpts {

    public static final int MAX_EXCERPT_CHARS = 1200;

    private Excerpts() {}

    public static String excerpt(String content) {
        if (content == null) {
            return "";
        }
        if (content.length() <= MAX_EXCERPT_CHARS) {
            return content;
        }
        return content.substring(0, MAX_EXCERPT_CHARS) + "…";
    }
}