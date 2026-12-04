package com.chabagan.ops.app.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/** A stand-in for an OpenAI-compatible chat-completions endpoint. Behaviour is set per test; every request is kept. */
public final class StubLlm implements AutoCloseable {

    /** What the stub does with one request. */
    public record Response(int status, String content, long delayMs) {
        public static Response ok(String content) {
            return new Response(200, content, 0);
        }

        public static Response status(int code) {
            return new Response(code, "{\"error\":\"stub\"}", 0);
        }

        public static Response slow(String content, long ms) {
            return new Response(200, content, ms);
        }
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    final HttpServer server;
    public final AtomicInteger hits = new AtomicInteger();
    public final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    public final List<String> authHeaders = new CopyOnWriteArrayList<>();
    public volatile Function<String, Response> behaviour = prompt -> Response.ok("{}");

    public StubLlm() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", ex -> {
            hits.incrementAndGet();
            authHeaders.add(String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
            JsonNode req = MAPPER.readTree(ex.getRequestBody().readAllBytes());
            requests.add(req);
            String prompt = req.path("messages").path(1).path("content").asText();
            Response r;
            try {
                r = behaviour.apply(prompt);
            } catch (RuntimeException e) {   // a test bug: say so instead of silently dropping the connection
                System.err.println("StubLlm: behaviour failed for prompt [" + prompt.replace("\n", " | ") + "]: " + e);
                r = Response.status(500);
            }
            if (r.delayMs() > 0) {
                try {
                    Thread.sleep(r.delayMs());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] body = r.status() == 200
                    ? MAPPER.writeValueAsBytes(java.util.Map.of("model", "stub-model-1",
                            "choices", List.of(java.util.Map.of("message", java.util.Map.of("role", "assistant", "content", r.content()))),
                            "usage", java.util.Map.of("total_tokens", 42)))
                    : r.content().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            try {
                ex.sendResponseHeaders(r.status(), body.length);
                ex.getResponseBody().write(body);
            } catch (IOException ignored) {
                // the client gave up (timeout)
            } finally {
                ex.close();
            }
        });
        server.start();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void reset() {
        hits.set(0);
        requests.clear();
        authHeaders.clear();
        behaviour = prompt -> Response.ok("{}");
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
