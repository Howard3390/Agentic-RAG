package com.agentic.rag.model;

/** The grounded answer cannot be verified (missing/invalid citations or model failure). */
public class AnswerException extends RuntimeException {

    private final String code;

    public AnswerException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}