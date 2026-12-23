package com.agentic.rag.workflow;

/** Thrown when an in-flight workflow is interrupted because the overall request timed out. */
public class RagCancelledException extends RuntimeException {
    public RagCancelledException() {
        super("request cancelled");
    }
}