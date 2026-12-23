package com.agentic.rag.retrieval;

/** Raised when an MCP retrieval tool or its payload is unusable. */
public class RetrievalException extends RuntimeException {

    private final String code;

    public RetrievalException(String code, String message) {
        super(message);
        this.code = code;
    }

    public RetrievalException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String code() {
        return code;
    }
}