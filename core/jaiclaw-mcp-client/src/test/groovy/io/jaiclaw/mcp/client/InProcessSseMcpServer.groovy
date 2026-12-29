package io.jaiclaw.mcp.client

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper

import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Minimal MCP server speaking the 2024-11-05 SSE transport, for client tests.
 * GET /sse streams an {@code endpoint} event, then JSON-RPC responses as
 * {@code message} events; POST /message accepts requests and answers 202.
 *
 * Tools: {@code echo} (returns args.text), {@code fail} (isError=true),
 * {@code add} (a + b).
 */
class InProcessSseMcpServer implements Closeable {

    static final ObjectMapper MAPPER = new ObjectMapper()

    final HttpServer server
    final List<String> calledTools = new CopyOnWriteArrayList<>()
    /** Authorization header of every request, as "GET &lt;value&gt;" / "POST &lt;value&gt;" ("none" when absent). */
    final List<String> authorizationHeaders = new CopyOnWriteArrayList<>()
    /** When set, sent as the endpoint event's data instead of the local /message url. */
    volatile String endpointOverride
    /** When true, tools/list also returns malformed entries (no name, blank name, non-string name). */
    volatile boolean malformedTools
    private final Map<Integer, OutputStream> streams = new java.util.concurrent.ConcurrentHashMap<>()
    private final CountDownLatch stopped = new CountDownLatch(1)
    private final AtomicInteger sessions = new AtomicInteger()

    InProcessSseMcpServer(int port = 0) {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0)
        server.executor = Executors.newCachedThreadPool { r ->
            def t = new Thread(r, "test-mcp-sse-server"); t.daemon = true; t
        }
        server.createContext("/sse") { HttpExchange ex -> handleSse(ex) }
        server.createContext("/message") { HttpExchange ex -> handleMessage(ex) }
    }

    InProcessSseMcpServer start() { server.start(); this }

    int getPort() { server.address.port }

    String getSseUrl() { "http://127.0.0.1:${port}/sse" }

    private void recordAuth(HttpExchange ex) {
        authorizationHeaders.add(ex.requestMethod + " " + (ex.requestHeaders.getFirst("Authorization") ?: "none"))
    }

    private void handleSse(HttpExchange ex) {
        recordAuth(ex)
        ex.responseHeaders.add("Content-Type", "text/event-stream")
        ex.responseHeaders.add("Cache-Control", "no-cache")
        ex.sendResponseHeaders(200, 0)
        OutputStream out = ex.responseBody
        int session = sessions.incrementAndGet()
        streams.put(session, out)
        synchronized (out) {
            String endpoint = endpointOverride ?: "/message?sessionId=${session}"
            out.write("event:endpoint\ndata:${endpoint}\n\n".getBytes(StandardCharsets.UTF_8))
            out.flush()
        }
        try {
            stopped.await()
        } finally {
            try { ex.close() } catch (ignored) {}
        }
    }

    private void handleMessage(HttpExchange ex) {
        recordAuth(ex)
        int session = Integer.parseInt(ex.requestURI.query.replaceFirst(/.*sessionId=(\d+).*/, '$1'))
        JsonNode req = MAPPER.readTree(ex.requestBody.readAllBytes())
        ex.sendResponseHeaders(202, -1)
        ex.close()
        if (!req.has("id") || req.get("id").isNull()) return   // notification

        def id = req.get("id").asInt()
        def method = req.get("method").asText()
        Map result
        switch (method) {
            case "initialize":
                result = [protocolVersion: "2024-11-05", capabilities: [tools: [:]],
                          serverInfo: [name: "test-mcp", version: "1.0"]]
                break
            case "tools/list":
                result = [tools: [
                        [name: "echo", description: "Echo the text back",
                         inputSchema: [type: "object", properties: [text: [type: "string"]], required: ["text"]]],
                        [name: "fail", description: "Always fails",
                         inputSchema: [type: "object", properties: [:]]],
                        [name: "add", description: "Add two numbers",
                         inputSchema: [type: "object", properties: [a: [type: "number"], b: [type: "number"]]]]
                ]]
                if (malformedTools) {
                    result.tools.addAll([[description: "no name at all"], [name: "  ", description: "blank"],
                                         [name: 42, description: "numeric name"], "not-an-object"])
                }
                break
            case "tools/call":
                def name = req.get("params").get("name").asText()
                def args = req.get("params").get("arguments")
                calledTools.add(name)
                if (name == "echo") {
                    result = [content: [[type: "text", text: args.get("text").asText()]], isError: false]
                } else if (name == "fail") {
                    result = [content: [[type: "text", text: "boom: remote failure"]], isError: true]
                } else if (name == "add") {
                    def sum = args.get("a").asDouble() + args.get("b").asDouble()
                    result = [content: [[type: "text", text: String.valueOf(sum)]], isError: false]
                } else {
                    sendSse(session, [jsonrpc: "2.0", id: id, error: [code: -32602, message: "Unknown tool: " + name]])
                    return
                }
                break
            default:
                sendSse(session, [jsonrpc: "2.0", id: id, error: [code: -32601, message: "Method not found"]])
                return
        }
        sendSse(session, [jsonrpc: "2.0", id: id, result: result])
    }

    private void sendSse(int session, Map payload) {
        byte[] bytes = "event:message\ndata:${MAPPER.writeValueAsString(payload)}\n\n".getBytes(StandardCharsets.UTF_8)
        OutputStream out = streams.get(session)
        if (out == null) return
        try {
            synchronized (out) { out.write(bytes); out.flush() }
        } catch (IOException ignored) {
            streams.remove(session)
        }
    }

    @Override
    void close() {
        stopped.countDown()
        server.stop(0)
        (server.executor as java.util.concurrent.ExecutorService).shutdownNow()
    }
}
