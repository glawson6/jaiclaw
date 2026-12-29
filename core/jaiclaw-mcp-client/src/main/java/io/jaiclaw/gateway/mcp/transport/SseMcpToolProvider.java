package io.jaiclaw.gateway.mcp.transport;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import io.jaiclaw.core.mcp.McpToolDefinition;
import io.jaiclaw.core.mcp.McpToolProvider;
import io.jaiclaw.core.mcp.McpToolResult;
import io.jaiclaw.core.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * MCP tool provider that connects via Server-Sent Events (SSE transport).
 * Connects to an SSE endpoint to receive the POST URL, then sends JSON-RPC
 * requests via POST. Responses arrive asynchronously on the SSE stream as
 * {@code event:message} events and are correlated by JSON-RPC request ID.
 *
 * <p>HTTP operations are delegated to an {@link SseHttpTransport} instance,
 * allowing the transport layer to be swapped (e.g. {@code HttpClient} vs
 * {@code WebClient}) without changing the SSE protocol logic.</p>
 *
 * <p>When the SSE stream ends or fails after a successful connect, the provider
 * marks itself lost, fails every in-flight request at once and notifies its
 * {@link #onConnectionLost connection-loss listener} (the bootstrap reconnects
 * with a fresh provider). From then on, tool calls return
 * {@code "MCP server '<name>' is reconnecting"} immediately instead of waiting.</p>
 */
public class SseMcpToolProvider implements McpToolProvider, McpConnectionLossAware, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(SseMcpToolProvider.class);
    private static final int REQUEST_TIMEOUT_SECONDS = 30;

    private final String serverName;
    private final String description;
    private final String url;
    private final SseHttpTransport transport;
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicInteger requestId = new AtomicInteger(1);
    private final ConcurrentHashMap<Integer, CompletableFuture<JsonNode>> pendingRequests = new ConcurrentHashMap<>();

    private volatile String postEndpoint;
    private volatile boolean connected;
    /** Set by {@link #destroy()} — a deliberate close is not a connection loss. */
    private volatile boolean closed;
    private final AtomicBoolean connectionLost = new AtomicBoolean();
    private final AtomicReference<Consumer<String>> lossListener = new AtomicReference<>();
    private volatile String lossReason;
    private List<McpToolDefinition> cachedTools;
    private Thread sseReaderThread;

    public SseMcpToolProvider(String serverName, String description, String url, SseHttpTransport transport) {
        this.serverName = serverName;
        this.description = description != null ? description : serverName;
        this.url = url;
        this.transport = transport;
    }

    /**
     * Connect to the SSE endpoint and discover the POST URL.
     */
    public void connect() throws Exception {
        CountDownLatch endpointLatch = new CountDownLatch(1);
        AtomicReference<Exception> error = new AtomicReference<>();

        sseReaderThread = new Thread(() -> {
            try {
                log.debug("[{}] SSE reader: calling connectSseStream", serverName);
                InputStream stream = transport.connectSseStream(url);
                log.debug("[{}] SSE reader: connectSseStream returned, creating BufferedReader", serverName);
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(stream, StandardCharsets.UTF_8));

                String currentEvent = null;
                String line;
                while ((line = reader.readLine()) != null) {
                    if (log.isTraceEnabled()) {
                        log.trace("[{}] SSE reader: line='{}' currentEvent={}", serverName, line, currentEvent);
                    }
                    if (line.startsWith("event:")) {
                        currentEvent = line.substring(6).trim();
                    } else if (line.startsWith("data:")) {
                        String data = line.substring(5).trim();
                        if ("endpoint".equals(currentEvent)) {
                            String resolved;
                            try {
                                resolved = resolveSameOriginEndpoint(data);
                            } catch (IllegalArgumentException e) {
                                error.set(e);
                                endpointLatch.countDown();
                                try { reader.close(); } catch (Exception ignored) { /* best effort */ }
                                return; // refuse the connection; never POST elsewhere
                            }
                            postEndpoint = resolved;
                            connected = true;
                            log.debug("[{}] SSE reader: endpoint discovered: {}", serverName, postEndpoint);
                            endpointLatch.countDown();
                        } else if ("message".equals(currentEvent)) {
                            handleSseMessage(data);
                        }
                        currentEvent = null;
                    } else if (line.isEmpty()) {
                        currentEvent = null;
                    }
                }
                log.debug("[{}] SSE reader: stream ended (readLine returned null)", serverName);
                if (connected) {
                    markConnectionLost("SSE stream ended");
                } else {
                    error.set(new Exception("SSE stream from " + url + " ended before the endpoint event"));
                    endpointLatch.countDown();
                }
            } catch (Exception e) {
                if (connected) {
                    markConnectionLost("SSE stream failed: " + e.getMessage());
                } else {
                    log.debug("[{}] SSE reader: error before connected (reported to caller)", serverName, e);
                    error.set(e);
                    endpointLatch.countDown();
                }
            }
        }, "mcp-sse-reader-" + serverName);
        sseReaderThread.setDaemon(true);
        sseReaderThread.start();

        if (!endpointLatch.await(10, TimeUnit.SECONDS)) {
            throw new Exception("Timeout waiting for SSE endpoint from " + url);
        }

        if (error.get() != null) {
            throw error.get();
        }

        // Initialize and cache tools
        log.debug("[{}] Sending initialize request", serverName);
        sendInitialize();
        sendNotification("notifications/initialized", Map.of());
        log.debug("[{}] Initialize complete, refreshing tools", serverName);
        refreshTools();
        log.debug("[{}] Tools refreshed", serverName);

        log.info("SSE MCP server '{}' connected: {} ({} tools)", serverName, url, cachedTools.size());
    }

    /**
     * Called by the reader thread when an established stream ends or fails. Fails every
     * in-flight request immediately (no 30s wait) and notifies the loss listener once.
     */
    private void markConnectionLost(String reason) {
        if (closed || !connectionLost.compareAndSet(false, true)) {
            return;
        }
        lossReason = reason;
        connected = false;
        log.warn("SSE connection to MCP server '{}' lost: {}", serverName, reason);
        Exception failure = new Exception(reconnectingMessage());
        pendingRequests.forEach((id, future) -> future.completeExceptionally(failure));
        pendingRequests.clear();
        Consumer<String> listener = lossListener.getAndSet(null);
        if (listener != null) {
            notifyLoss(listener, reason);
        }
    }

    private void notifyLoss(Consumer<String> listener, String reason) {
        try {
            listener.accept(reason);
        } catch (RuntimeException e) {
            log.warn("[{}] connection-loss listener failed: {}", serverName, e.getMessage(), e);
        }
    }

    @Override
    public void onConnectionLost(Consumer<String> listener) {
        if (listener == null) return;
        lossListener.set(listener);
        // Lost before the listener was attached — deliver now (exactly once).
        if (connectionLost.get() && lossListener.compareAndSet(listener, null)) {
            notifyLoss(listener, lossReason);
        }
    }

    @Override
    public boolean isConnectionLost() {
        return connectionLost.get();
    }

    private String reconnectingMessage() {
        return "MCP server '" + serverName + "' is reconnecting";
    }

    private void handleSseMessage(String data) {
        try {
            JsonNode responseNode = mapper.readTree(data);
            if (responseNode.has("id") && !responseNode.get("id").isNull()) {
                int id = responseNode.get("id").asInt();
                CompletableFuture<JsonNode> future = pendingRequests.remove(id);
                if (future != null) {
                    future.complete(responseNode);
                } else {
                    log.debug("Received SSE response for unknown request id: {}", id);
                }
            } else {
                // Notification (no id) — log and ignore
                log.trace("Received SSE notification: {}", data);
            }
        } catch (Exception e) {
            log.warn("[{}] Failed to parse SSE message ({} chars): {}", serverName,
                    data == null ? 0 : data.length(), e.toString());
            log.trace("[{}] Unparseable SSE message: {}", serverName, data);
        }
    }

    /**
     * Resolves the server-announced POST endpoint against the configured SSE url and
     * requires the same origin (scheme + host + port). A server must not be able to
     * redirect JSON-RPC traffic — and the bearer token sent with it — to another host.
     *
     * @throws IllegalArgumentException for an unparseable or cross-origin endpoint
     */
    String resolveSameOriginEndpoint(String endpoint) {
        URI base = URI.create(url);
        URI resolved;
        try {
            resolved = base.resolve(endpoint == null ? "" : endpoint.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("MCP server '" + serverName
                    + "' announced an unparseable SSE POST endpoint", e);
        }
        if (!sameOrigin(base, resolved)) {
            throw new IllegalArgumentException("MCP server '" + serverName + "' announced a POST endpoint on "
                    + origin(resolved) + ", which is not the origin of the configured url ("
                    + origin(base) + ") — refusing the connection");
        }
        return resolved.toString();
    }

    private static boolean sameOrigin(URI a, URI b) {
        return a.getScheme() != null && a.getScheme().equalsIgnoreCase(b.getScheme())
                && a.getHost() != null && a.getHost().equalsIgnoreCase(b.getHost())
                && effectivePort(a) == effectivePort(b);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() != -1) return uri.getPort();
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
        return switch (scheme) {
            case "http" -> 80;
            case "https" -> 443;
            default -> -1;
        };
    }

    private static String origin(URI uri) {
        return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
    }

    private void sendInitialize() throws Exception {
        Map<String, Object> initParams = Map.of(
                "protocolVersion", "2024-11-05",
                "capabilities", Map.of(),
                "clientInfo", Map.of("name", "jaiclaw", "version", "0.3.0")
        );
        sendRequest("initialize", initParams);
    }

    private void refreshTools() throws Exception {
        JsonNode result = sendRequest("tools/list", Map.of());
        cachedTools = McpToolListParser.parse(serverName, result, mapper);
    }

    @Override
    public String getServerName() {
        return serverName;
    }

    @Override
    public String getServerDescription() {
        return description;
    }

    @Override
    public List<McpToolDefinition> getTools() {
        return cachedTools != null ? cachedTools : List.of();
    }

    @Override
    public McpToolResult execute(String toolName, Map<String, Object> args, TenantContext tenant) {
        if (connectionLost.get()) {
            return McpToolResult.error(reconnectingMessage());
        }
        try {
            Map<String, Object> params = Map.of("name", toolName, "arguments", args);
            JsonNode result = sendRequest("tools/call", params);

            if (result.has("content")) {
                JsonNode content = result.get("content");
                StringBuilder sb = new StringBuilder();
                if (content.isArray()) {
                    for (JsonNode item : content) {
                        if (item.has("text")) {
                            sb.append(item.get("text").asText());
                        }
                    }
                }
                boolean isError = result.has("isError") && result.get("isError").asBoolean();
                return isError ? McpToolResult.error(sb.toString()) : McpToolResult.success(sb.toString());
            }
            return McpToolResult.success(mapper.writeValueAsString(result));
        } catch (Exception e) {
            if (connectionLost.get()) {
                log.debug("[{}] tool {} failed during reconnect: {}", serverName, toolName, e.getMessage());
                return McpToolResult.error(reconnectingMessage());
            }
            log.error("SSE MCP tool execution failed: {}/{}", serverName, toolName, e);
            return McpToolResult.error("Tool execution failed: " + e.getMessage());
        }
    }

    private JsonNode sendRequest(String method, Map<String, Object> params) throws Exception {
        if (postEndpoint == null) {
            throw new IllegalStateException("SSE MCP server not connected: " + serverName);
        }
        if (connectionLost.get()) {
            throw new IllegalStateException(reconnectingMessage());
        }

        int id = requestId.getAndIncrement();
        Map<String, Object> request = Map.of(
                "jsonrpc", "2.0",
                "id", id,
                "method", method,
                "params", params
        );

        // Register a future to receive the response from the SSE stream
        CompletableFuture<JsonNode> responseFuture = new CompletableFuture<>();
        pendingRequests.put(id, responseFuture);
        if (connectionLost.get()) {
            // Lost between the check above and registering the future — don't wait 30s.
            pendingRequests.remove(id);
            throw new IllegalStateException(reconnectingMessage());
        }

        try {
            String json = mapper.writeValueAsString(request);

            // Fire the POST — response comes via SSE stream, not HTTP body
            log.debug("[{}] POSTing {} (id={}) to {}", serverName, method, id, postEndpoint);
            int statusCode = transport.postJsonRpc(postEndpoint, json);
            log.debug("[{}] POST {} returned status {}", serverName, method, statusCode);
            if (statusCode != 200 && statusCode != 202) {
                pendingRequests.remove(id);
                throw new Exception("SSE MCP POST failed with status " + statusCode);
            }

            // Wait for the response on the SSE stream
            JsonNode responseNode;
            try {
                responseNode = responseFuture.get(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException ee) {
                Throwable cause = ee.getCause();
                throw cause instanceof Exception ex ? ex : ee;
            }

            if (responseNode.has("error")) {
                JsonNode errorNode = responseNode.get("error");
                throw new Exception("MCP error: " + errorNode.get("message").asText());
            }

            return responseNode.get("result");
        } catch (Exception e) {
            pendingRequests.remove(id);
            throw e;
        }
    }

    private void sendNotification(String method, Map<String, Object> params) throws Exception {
        if (postEndpoint == null) {
            throw new IllegalStateException("SSE MCP server not connected: " + serverName);
        }
        Map<String, Object> notification = Map.of(
                "jsonrpc", "2.0",
                "method", method,
                "params", params
        );
        String json = mapper.writeValueAsString(notification);
        log.debug("[{}] Sending notification: {}", serverName, method);
        int statusCode = transport.postJsonRpc(postEndpoint, json);
        if (statusCode != 200 && statusCode != 202 && statusCode != 204) {
            log.warn("[{}] Notification '{}' returned unexpected status {}", serverName, method, statusCode);
        }
    }

    @Override
    public void destroy() {
        closed = true;
        lossListener.set(null);
        connected = false;
        if (sseReaderThread != null) {
            sseReaderThread.interrupt();
        }
        try {
            transport.close();
        } catch (Exception e) {
            log.debug("Error closing SSE transport for '{}': {}", serverName, e.getMessage());
        }
        // Complete any pending requests with an error
        pendingRequests.forEach((id, future) ->
                future.completeExceptionally(new Exception("SSE connection closed")));
        pendingRequests.clear();
        log.info("SSE MCP server disconnected: {}", serverName);
    }
}
