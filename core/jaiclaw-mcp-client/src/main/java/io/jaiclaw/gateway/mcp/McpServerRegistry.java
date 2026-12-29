package io.jaiclaw.gateway.mcp;

import io.jaiclaw.core.mcp.McpResourceProvider;
import io.jaiclaw.core.mcp.McpToolProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry of MCP tool and resource providers keyed by server name.
 * The gateway uses this to route incoming MCP requests to the correct provider.
 *
 * <p>Two kinds of tool provider live here: <em>hosted</em> providers (application
 * {@code McpToolProvider} beans, registered with {@link #register}) and
 * <em>client connections</em> to remote servers configured under
 * {@code jaiclaw.mcp-servers.*} (registered by {@link McpServerConfigBootstrap}
 * with {@link #registerClient}). Gateway routes must use the {@code ...ForGateway}
 * accessors: they hide a client connection unless its entry sets
 * {@code expose-via-gateway: true}, so the gateway never re-publishes a remote
 * server (and the credential the client holds for it) by accident. Hosted
 * providers are always visible.
 */
public class McpServerRegistry {

    private static final Logger log = LoggerFactory.getLogger(McpServerRegistry.class);

    private final Map<String, McpToolProvider> toolProviders = new ConcurrentHashMap<>();
    private final Map<String, McpResourceProvider> resourceProviders = new ConcurrentHashMap<>();
    /** Client-connection server names -> whether the gateway may expose them. */
    private final Map<String, Boolean> clientConnections = new ConcurrentHashMap<>();

    public McpServerRegistry() {}

    /** Backward-compatible constructor — tools only. */
    public McpServerRegistry(List<McpToolProvider> toolProviders) {
        toolProviders.forEach(this::register);
    }

    /** Full constructor — tools and resources. */
    public McpServerRegistry(List<McpToolProvider> toolProviders, List<McpResourceProvider> resourceProviders) {
        toolProviders.forEach(this::register);
        resourceProviders.forEach(this::registerResource);
    }

    /** Registers a hosted provider (always reachable through the gateway). */
    public void register(McpToolProvider provider) {
        toolProviders.put(provider.getServerName(), provider);
        clientConnections.remove(provider.getServerName());
        log.info("Registered MCP server: {} ({} tools)", provider.getServerName(), provider.getTools().size());
    }

    /**
     * Registers a client connection to a remote server configured under
     * {@code jaiclaw.mcp-servers.<name>}.
     *
     * @param exposeViaGateway whether gateway routes may reach it ({@code expose-via-gateway})
     */
    public void registerClient(McpToolProvider provider, boolean exposeViaGateway) {
        clientConnections.put(provider.getServerName(), exposeViaGateway);
        toolProviders.put(provider.getServerName(), provider);
        log.info("Registered MCP client connection: {} ({} tools, gateway-exposed={})",
                provider.getServerName(), provider.getTools().size(), exposeViaGateway);
    }

    /** True when {@code serverName} was registered by the config bootstrap (a client connection). */
    public boolean isClientConnection(String serverName) {
        return clientConnections.containsKey(serverName);
    }

    /** False only for a client connection whose entry does not set {@code expose-via-gateway: true}. */
    public boolean isGatewayVisible(String serverName) {
        return clientConnections.getOrDefault(serverName, Boolean.TRUE);
    }

    /** {@link #get} for gateway routes: empty for a client connection that is not gateway-exposed. */
    public Optional<McpToolProvider> getForGateway(String serverName) {
        return isGatewayVisible(serverName) ? get(serverName) : Optional.empty();
    }

    /** {@link #getResourceProvider} for gateway routes (same visibility rule as {@link #getForGateway}). */
    public Optional<McpResourceProvider> getResourceProviderForGateway(String serverName) {
        return isGatewayVisible(serverName) ? getResourceProvider(serverName) : Optional.empty();
    }

    public boolean hasGatewayToolProvider(String serverName) {
        return isGatewayVisible(serverName) && hasToolProvider(serverName);
    }

    public boolean hasGatewayResourceProvider(String serverName) {
        return isGatewayVisible(serverName) && hasResourceProvider(serverName);
    }

    /** {@link #serverNames} without client connections that are not gateway-exposed. */
    public List<String> gatewayServerNames() {
        return serverNames().stream().filter(this::isGatewayVisible).toList();
    }

    public void registerResource(McpResourceProvider provider) {
        resourceProviders.put(provider.getServerName(), provider);
        log.info("Registered MCP resource server: {} ({} resources)", provider.getServerName(), provider.getResources().size());
    }

    public Optional<McpToolProvider> get(String serverName) {
        return Optional.ofNullable(toolProviders.get(serverName));
    }

    public Optional<McpResourceProvider> getResourceProvider(String serverName) {
        return Optional.ofNullable(resourceProviders.get(serverName));
    }

    public boolean hasToolProvider(String serverName) {
        return toolProviders.containsKey(serverName);
    }

    public boolean hasResourceProvider(String serverName) {
        return resourceProviders.containsKey(serverName);
    }

    /** Returns the union of all server names (tool + resource providers). */
    public List<String> serverNames() {
        Set<String> names = new LinkedHashSet<>(toolProviders.keySet());
        names.addAll(resourceProviders.keySet());
        return List.copyOf(names);
    }

    public int size() {
        return serverNames().size();
    }
}
