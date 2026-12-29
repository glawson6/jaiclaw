package io.jaiclaw.gateway.mcp;

import io.jaiclaw.config.McpServerProperties.McpServerEntry;
import io.jaiclaw.core.mcp.McpToolDefinition;
import io.jaiclaw.core.mcp.McpToolProvider;
import io.jaiclaw.core.mcp.McpToolResult;
import io.jaiclaw.core.tenant.TenantContext;
import io.jaiclaw.gateway.mcp.transport.McpConnectionLossAware;
import org.springframework.beans.factory.DisposableBean;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Applies a server's {@code tools} allow-list ({@code jaiclaw.mcp-servers.<name>.tools})
 * at the provider layer, so every consumer of a client connection — the agent bridge
 * and the gateway routes alike — sees and can call only the allowed tools.
 * An empty allow-list allows nothing; {@code ["*"]} needs no decorator.
 *
 * <p>Connection-loss notification and close are delegated, so the bootstrap's
 * reconnect path works unchanged on the decorated provider.
 */
public final class AllowListMcpToolProvider implements McpToolProvider, McpConnectionLossAware, DisposableBean {

    private final McpToolProvider delegate;
    private final McpServerEntry config;

    public AllowListMcpToolProvider(McpToolProvider delegate, McpServerEntry config) {
        if (delegate == null) throw new IllegalArgumentException("delegate must not be null");
        if (config == null) throw new IllegalArgumentException("config must not be null");
        this.delegate = delegate;
        this.config = config;
    }

    /**
     * Wraps {@code provider} unless the entry allows every tool ({@code ["*"]}).
     */
    public static McpToolProvider wrap(McpToolProvider provider, McpServerEntry config) {
        if (provider == null || config == null || config.allowsAllTools()
                || provider instanceof AllowListMcpToolProvider) {
            return provider;
        }
        return new AllowListMcpToolProvider(provider, config);
    }

    /** The undecorated provider. */
    public McpToolProvider delegate() {
        return delegate;
    }

    @Override
    public String getServerName() {
        return delegate.getServerName();
    }

    @Override
    public String getServerDescription() {
        return delegate.getServerDescription();
    }

    @Override
    public List<McpToolDefinition> getTools() {
        return delegate.getTools().stream()
                .filter(tool -> tool != null && config.allowsTool(tool.name()))
                .toList();
    }

    @Override
    public McpToolResult execute(String toolName, Map<String, Object> args, TenantContext tenant) {
        if (!config.allowsTool(toolName)) {
            // Same answer as for a tool the server does not have.
            return McpToolResult.error("Unknown tool: " + toolName);
        }
        return delegate.execute(toolName, args, tenant);
    }

    @Override
    public void onConnectionLost(Consumer<String> listener) {
        if (delegate instanceof McpConnectionLossAware lossAware) {
            lossAware.onConnectionLost(listener);
        }
    }

    @Override
    public boolean isConnectionLost() {
        return delegate instanceof McpConnectionLossAware lossAware && lossAware.isConnectionLost();
    }

    @Override
    public void destroy() throws Exception {
        if (delegate instanceof DisposableBean disposable) {
            disposable.destroy();
        }
    }

    @Override
    public String toString() {
        return "AllowListMcpToolProvider[" + delegate.getServerName() + ", tools=" + config.tools() + "]";
    }
}
