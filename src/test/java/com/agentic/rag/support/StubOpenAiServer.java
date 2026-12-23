package com.agentic.rag.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/** Local HTTP stub emulating an OpenAI-compatible /chat/completions endpoint. */
public final class StubOpenAiServer implements AutoCloseable {

    public static final ObjectMapper MAPPER = new ObjectMapper();

    public record Recorded(String path, String authorization, JsonNode body) {
        public String systemPrompt() {
            return messageContent(0);
        }

        public String userPrompt() {
            return messageContent(1);
        }

        public String messageContent(int index) {
            JsonNode messages = body.path("messages");
            if (messages.isArray() && index < messages.size()) {
                return messages.get(index).path("content").asText("");
            }
            return "";
        }
    }

    public record Reply(int status, String body, long delayMs) {
        public static Reply ok(String content) {
            return new Reply(200, chatCompletion(content), 0);
        }

        public static Reply error(int status, String message) {
            ObjectNode root = MAPPER.createObjectNode();
            ObjectNode error = root.putObject("error");
            error.put("message", message);
            error.put("type", "stub_error");
            return new Reply(status, root.toString(), 0);
        }

        public Reply withDelay(long delay) {
            return new Reply(status, body, delay);
        }
    }

    public static String chatCompletion(String content) {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("id", "chatcmpl-stub");
        root.put("object", "chat.completion");
        root.put("created", 1700000000L);
        root.put("model", "stub-model");
        ArrayNode choices = root.putArray("choices");
        ObjectNode choice = choices.addObject();
        choice.put("index", 0);
        ObjectNode message = choice.putObject("message");
        message.put("role", "assistant");
        message.put("content", content);
        choice.put("finish_reason", "stop");
        ObjectNode usage = root.putObject("usage");
        usage.put("prompt_tokens", 10);
        usage.put("completion_tokens", 5);
        usage.put("total_tokens", 15);
        return root.toString();
    }

    public static String judgeJson(boolean sufficient, String reason, List<String> missing, List<Integer> ids) {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("sufficient", sufficient);
        root.put("reason", reason);
        ArrayNode missingNode = root.putArray("missing_info");
        missing.forEach(missingNode::add);
        ArrayNode idsNode = root.putArray("supporting_ids");
        ids.forEach(idsNode::add);
        return root.toString();
    }

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final List<Recorded> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger callCounter = new AtomicInteger();
    private volatile Function<Recorded, Reply> responder;

    public StubOpenAiServer() throws IOException {
        this.responder = this::defaultReply;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.createContext("/", this::handle);
        this.server.setExecutor(executor);
        this.server.start();
    }

    public void setResponder(Function<Recorded, Reply> responder) {
        this.responder = responder;
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + port() + "/v1";
    }

    public List<Recorded> requests() {
        return List.copyOf(requests);
    }

    public int callCount() {
        return callCounter.get();
    }

    public void reset() {
        requests.clear();
        callCounter.set(0);
        responder = this::defaultReply;
    }

    private Reply defaultReply(Recorded request) {
        String system = request.systemPrompt();
        if (system.contains("证据充分性判定器")) {
            return Reply.ok(judgeJson(true, "两条证据形成完整关联", List.of(), List.of(1)));
        }
        return Reply.ok("这是来自模型的中文回答。[1]");
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            String bodyText = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonNode body = MAPPER.readTree(bodyText);
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            Recorded recorded = new Recorded(exchange.getRequestURI().getPath(), authorization, body);
            requests.add(recorded);
            callCounter.incrementAndGet();
            Reply reply = responder.apply(recorded);
            if (reply.delayMs() > 0) {
                try {
                    Thread.sleep(reply.delayMs());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    exchange.close();
                    return;
                }
            }
            byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(reply.status(), bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        } catch (IOException | RuntimeException e) {
            try {
                exchange.sendResponseHeaders(500, -1);
            } catch (IOException ignored) {
                // client already closed connection (e.g. timeout test)
            }
        } finally {
            exchange.close();
        }
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}