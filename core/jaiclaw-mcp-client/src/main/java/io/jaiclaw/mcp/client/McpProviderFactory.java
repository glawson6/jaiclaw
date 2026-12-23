package io.jaiclaw.mcp.client;

import io.jaiclaw.config.McpServerProperties.McpServerEntry;
import io.jaiclaw.core.mcp.McpToolProvider;

/**
 * Creates and connects an {@link McpToolProvider} for one configured server.
 * The default is {@code McpTransportFactory::create}; tests substitute stubs.
 */
@FunctionalInterface
public interface McpProviderFactory {

    /**
     * @throws IllegalArgumentException for misconfiguration (never retried)
     * @throws Exception                for connection failures (retried when enabled)
     */
    McpToolProvider create(String serverName, McpServerEntry config) throws Exception;
}
