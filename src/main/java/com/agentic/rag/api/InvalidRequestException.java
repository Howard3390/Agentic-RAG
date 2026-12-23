package com.agentic.rag.api;

/** Invalid request parameter (HTTP 400). */
public class InvalidRequestException extends RuntimeException {
    public InvalidRequestException(String message) {
        super(message);
    }
}