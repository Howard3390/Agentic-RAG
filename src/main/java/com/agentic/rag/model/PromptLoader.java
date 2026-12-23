package com.agentic.rag.model;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Loads UTF-8 prompt templates from {@code src/main/resources/prompts/}. */
public final class PromptLoader {

    private PromptLoader() {}

    public static String load(String classpathResource) {
        String location = classpathResource.startsWith("/") ? classpathResource.substring(1) : classpathResource;
        try (InputStream in = PromptLoader.class.getClassLoader().getResourceAsStream(location)) {
            if (in == null) {
                throw new IllegalStateException("Prompt resource not found: " + location);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read prompt resource: " + location, e);
        }
    }
}