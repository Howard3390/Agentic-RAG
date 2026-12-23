package com.agentic.rag.model;

/** Raised by model gateways when the underlying model call fails or is misconfigured. */
public class ModelInvocationException extends RuntimeException {

    private final String code;

    public ModelInvocationException(String code, String message) {
        super(message);
        this.code = code;
    }

    public ModelInvocationException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String code() {
        return code;
    }
}