package io.jaiclaw.gateway.mcp.transport;

import java.util.function.Consumer;

/**
 * Implemented by MCP tool providers that hold a long-lived connection (the SSE
 * transport) and can tell when it drops after a successful connect.
 *
 * <p>{@code McpServerConfigBootstrap} subscribes on every connection it makes and,
 * on loss, re-runs its connect + backoff path for that server.
 */
public interface McpConnectionLossAware {

    /**
     * Registers the callback run (once) when the connection is lost — the stream
     * ended or failed — but not when the provider is closed deliberately. If the
     * connection is already lost, the callback runs immediately on the caller's thread.
     *
     * @param listener receives a short human-readable reason
     */
    void onConnectionLost(Consumer<String> listener);

    /** True after the connection dropped (and until this provider is discarded). */
    boolean isConnectionLost();
}
