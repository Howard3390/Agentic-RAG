package com.agentic.rag.api;

/** HTTP status paired with the response body. */
public record RagResult(int httpStatus, RagResponse body) {}