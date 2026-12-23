package io.jaiclaw.mcp.client;

import io.jaiclaw.config.McpServerProperties.McpServerEntry;
import io.jaiclaw.core.mcp.McpToolProvider;

/**
 * Callback fired by {@code McpServerConfigBootstrap} each time a configured
 * {@code jaiclaw.mcp-servers.<name>} server is connected — at startup, or later
 * when a server that was down comes up on a background retry.
 *
 * <p>Implementations must be idempotent per server name: a server can be
 * announced more than once over the application's lifetime.
 */
@FunctionalInterface
public interface McpServerConnectionListener {

    /**
     * @param serverName config key under {@code jaiclaw.mcp-servers}
     * @param config     the server's configuration entry
     * @param provider   the connected, initialised provider (tools already listed)
     */
    void onConnected(String serverName, McpServerEntry config, McpToolProvider provider);
}
