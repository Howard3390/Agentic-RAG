package com.agentic.rag.mcp;

import com.agentic.rag.config.RagProperties;
import com.agentic.rag.retrieval.RetrievalException;
import com.agentic.rag.util.ErrorSanitizer;
import io.agentscope.core.tool.mcp.McpClientBuilder;
import io.agentscope.core.tool.mcp.McpClientWrapper;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Uses the AgentScope Java MCP client integration ({@link McpClientBuilder} /
 * {@link McpClientWrapper}) for stdio initialize / tool call / close. The wrapper returns the
 * raw {@code CallToolResult}, keeping {@code isError}, {@code structuredContent} and text blocks.
 *
 * <p>Every invocation launches a fresh stdio process with per-dataset environment variables,
 * enforces a concurrency limit, and closes the client plus reaps the server process and all
 * child/worker processes on success, timeout, cancellation or failure.
 */
public class AgentScopeMcpToolInvoker implements McpToolInvoker {

    private static final Duration INIT_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration INIT_WAIT = Duration.ofSeconds(40);

    private final List<String> protocolVersions;
    private final Semaphore permits;
    private final Object launchLock = new Object();
    private final ProcessTreeReaper reaper = new ProcessTreeReaper();
    private final AtomicInteger sequence = new AtomicInteger();

    public AgentScopeMcpToolInvoker(RagProperties properties) {
        this(properties.getMcp().getProtocolVersions(), properties.getMcp().getMaxConcurrent());
    }

    public AgentScopeMcpToolInvoker(String protocolVersions, int maxConcurrent) {
        List<String> parsed = Arrays.stream((protocolVersions == null ? "" : protocolVersions).split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .toList();
        this.protocolVersions = parsed.isEmpty()
                ? List.of("2024-11-05", "2025-03-26", "2025-06-18", "2025-11-25")
                : parsed;
        this.permits = new Semaphore(Math.max(1, maxConcurrent), true);
    }

    @Override
    public Map<String, Object> invoke(McpInvocation invocation) {
        String command = invocation.command();
        if (command == null || command.isBlank()) {
            throw new RetrievalException("RETRIEVAL_CONFIG_MISSING", "检索依赖配置不完整");
        }
        if (looksLikePath(command) && !Files.isRegularFile(Path.of(command))) {
            throw new RetrievalException("MCP_START_FAILED", "无法启动检索工具进程");
        }
        List<String> args = invocation.args() == null ? List.of() : invocation.args();
        Map<String, String> env = invocation.env() == null ? Map.of() : invocation.env();
        Duration timeout = invocation.timeout() == null ? Duration.ofSeconds(60) : invocation.timeout();
        String clientName = invocation.clientName() + "-" + sequence.incrementAndGet();

        try {
            permits.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RetrievalException("MCP_INTERRUPTED", "检索调用已取消");
        }
        McpClientWrapper wrapper = null;
        List<ProcessHandle> roots = List.of();
        McpSchema.CallToolResult result;
        try {
            // The launch + initialize window is serialized so the new direct child of this JVM
            // can be attributed to this invocation without relying on Windows command lines.
            synchronized (launchLock) {
                Set<ProcessHandle> before = reaper.directChildren();
                try {
                    wrapper = McpClientBuilder.create(clientName)
                            .stdioTransport(command, args, env)
                            .protocolVersions(protocolVersions.toArray(String[]::new))
                            .timeout(timeout)
                            .initializationTimeout(INIT_TIMEOUT)
                            .buildSync();
                    try {
                        wrapper.initialize().block(INIT_WAIT);
                    } catch (RuntimeException e) {
                        if (isTimeout(e)) {
                            throw new RetrievalException("MCP_TIMEOUT", "检索工具初始化超时");
                        }
                        throw classifyStartupFailure(e);
                    }
                } finally {
                    roots = reaper.newDirectChildren(before, command);
                }
            }
            try {
                result = wrapper.callTool(invocation.toolName(), invocation.arguments())
                        .block(timeout.plusMillis(500));
            } catch (RuntimeException e) {
                throw classifyCallFailure(e);
            }
            if (result == null) {
                throw new RetrievalException("MCP_TIMEOUT", "检索工具未在限定时间内返回结果");
            }
        } finally {
            reaper.reapTree(reaper.tree(roots));
            if (wrapper != null) {
                try {
                    wrapper.close();
                } catch (RuntimeException ignored) {
                    // processes were already reaped; closing is best effort
                }
            }
            // Final sweep in case anything was spawned right before close.
            reaper.reapTree(reaper.tree(roots));
            permits.release();
        }
        return McpPayloadParser.parse(result);
    }

    private static boolean looksLikePath(String command) {
        return command.contains("/") || command.contains("\\");
    }

    private RetrievalException classifyStartupFailure(RuntimeException e) {
        if (chainHas(e, "McpError") || messageContains(e, "Unsupported protocol version")) {
            return new RetrievalException("MCP_PROTOCOL_ERROR", "检索工具协议握手失败", e);
        }
        if (messageContains(e, "Failed to start process")
                || messageContains(e, "Cannot run program")
                || messageContains(e, "CreateProcess")) {
            return new RetrievalException("MCP_START_FAILED", "无法启动检索工具进程", e);
        }
        if (messageContains(e, "initialize") || messageContains(e, "protocol")) {
            return new RetrievalException("MCP_PROTOCOL_ERROR", "检索工具协议握手失败", e);
        }
        return new RetrievalException("MCP_TRANSPORT_ERROR", "检索工具通信失败", e);
    }

    private RetrievalException classifyCallFailure(RuntimeException e) {
        if (isTimeout(e)) {
            return new RetrievalException("MCP_TIMEOUT", "检索工具响应超时", e);
        }
        if (chainHas(e, "McpError")) {
            String raw = ErrorSanitizer.sanitize(e.getMessage());
            return new RetrievalException("MCP_TOOL_ERROR", raw.isEmpty() ? "检索工具返回错误" : raw, e);
        }
        return new RetrievalException("MCP_TRANSPORT_ERROR", "检索工具通信失败", e);
    }

    private static boolean isTimeout(Throwable error) {
        for (Throwable current = error; current != null && current != current.getCause(); current = current.getCause()) {
            if (current instanceof TimeoutException) {
                return true;
            }
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase();
                if (lower.contains("timeout") || lower.contains("timed out") || message.contains("超时")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean chainHas(Throwable error, String typeOrMessagePart) {
        for (Throwable current = error; current != null && current != current.getCause(); current = current.getCause()) {
            if (current.getClass().getName().contains(typeOrMessagePart)
                    || current.getClass().getSimpleName().contains(typeOrMessagePart)) {
                return true;
            }
            String message = current.getMessage();
            if (message != null && message.contains(typeOrMessagePart)) {
                return true;
            }
        }
        return false;
    }

    private static boolean messageContains(Throwable error, String part) {
        String lowerPart = part.toLowerCase();
        for (Throwable current = error; current != null && current != current.getCause(); current = current.getCause()) {
            String message = current.getMessage();
            if (message != null && message.toLowerCase().contains(lowerPart)) {
                return true;
            }
        }
        return false;
    }
}