package com.agentic.rag.model;

/** The Judge model result cannot be used safely (invalid JSON, schema violation, timeout, ...). */
public class JudgeException extends RuntimeException {

    private final String code;

    public JudgeException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}