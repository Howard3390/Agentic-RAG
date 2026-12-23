package com.agentic.rag.mcp;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Reaps the stdio MCP server process and all of its descendants (e.g. the LinearRAG bridge's
 * Python worker). On Windows {@link ProcessHandle.Info#commandLine()} is not available, so the
 * invocation's direct child process is identified during a serialized launch window instead of
 * by scanning command lines.
 */
final class ProcessTreeReaper {

    Set<ProcessHandle> directChildren() {
        return ProcessHandle.current().children().collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /** Finds direct child processes created during this invocation's serialized launch window. */
    List<ProcessHandle> newDirectChildren(Set<ProcessHandle> before, String command) {
        List<ProcessHandle> fresh = new ArrayList<>();
        for (ProcessHandle child : directChildren()) {
            if (!before.contains(child)) {
                fresh.add(child);
            }
        }
        if (fresh.isEmpty()) {
            return fresh;
        }
        String expectedPath = normalizePath(command);
        String expectedBase = baseName(command);
        List<ProcessHandle> matched = new ArrayList<>();
        for (ProcessHandle child : fresh) {
            String executable = executableOf(child);
            if (executable.isEmpty()) {
                continue;
            }
            if (expectedPath != null && executable.equalsIgnoreCase(expectedPath)) {
                matched.add(child);
                continue;
            }
            String base = baseName(executable);
            if (expectedBase != null && (base.equals(expectedBase)
                    || base.startsWith(expectedBase + ".")
                    || base.equals(expectedBase + ".exe"))) {
                matched.add(child);
            }
        }
        if (!matched.isEmpty()) {
            return matched;
        }
        // Fallback: any new direct child that is not a console host shim.
        for (ProcessHandle child : fresh) {
            String base = baseName(executableOf(child));
            if (!"conhost".equals(base) && !"conhost.exe".equals(base)) {
                matched.add(child);
            }
        }
        return matched;
    }

    /** Captures roots plus every current descendant, children before parents (post-order). */
    List<ProcessHandle> tree(List<ProcessHandle> roots) {
        List<ProcessHandle> ordered = new ArrayList<>();
        Set<Long> seen = new LinkedHashSet<>();
        for (ProcessHandle root : roots) {
            collectPostOrder(root, ordered, seen);
        }
        return ordered;
    }

    private static void collectPostOrder(ProcessHandle handle, List<ProcessHandle> out, Set<Long> seen) {
        if (handle == null || !seen.add(handle.pid())) {
            return;
        }
        handle.descendants().forEach(child -> collectPostOrder(child, out, seen));
        out.add(handle);
    }

    void reapTree(List<ProcessHandle> postOrderTree) {
        if (postOrderTree == null || postOrderTree.isEmpty()) {
            return;
        }
        List<ProcessHandle> alive = postOrderTree.stream().filter(ProcessHandle::isAlive).toList();
        for (ProcessHandle handle : alive) {
            try {
                handle.destroy();
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        waitDead(alive, Duration.ofMillis(400));
        for (ProcessHandle handle : alive) {
            if (handle.isAlive()) {
                try {
                    handle.destroyForcibly();
                } catch (RuntimeException ignored) {
                    // best effort
                }
            }
        }
        waitDead(alive, Duration.ofMillis(1200));
    }

    private static void waitDead(List<ProcessHandle> handles, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        for (ProcessHandle handle : handles) {
            while (handle.isAlive() && System.nanoTime() < deadline) {
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private static String executableOf(ProcessHandle handle) {
        try {
            return handle.info().command().orElse("");
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String normalizePath(String command) {
        if (command == null || !(command.contains("/") || command.contains("\\"))) {
            return null;
        }
        try {
            return Path.of(command).toAbsolutePath().normalize().toString();
        } catch (RuntimeException e) {
            return command;
        }
    }

    private static String baseName(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.trim();
        int slash = Math.max(text.lastIndexOf('/'), text.lastIndexOf('\\'));
        if (slash >= 0) {
            text = text.substring(slash + 1);
        }
        text = text.toLowerCase(Locale.ROOT);
        return text.endsWith(".exe") ? text.substring(0, text.length() - 4) : text;
    }
}