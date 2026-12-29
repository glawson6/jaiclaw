package io.jaiclaw.gateway.mcp;

import io.jaiclaw.config.JaiClawProperties;
import io.jaiclaw.config.McpServerProperties;
import io.jaiclaw.config.McpServerProperties.McpServerEntry;
import io.jaiclaw.core.mcp.McpToolProvider;
import io.jaiclaw.gateway.mcp.transport.McpConnectionLossAware;
import io.jaiclaw.gateway.mcp.transport.McpTransportFactory;
import io.jaiclaw.mcp.client.McpProviderFactory;
import io.jaiclaw.mcp.client.McpReconnectPolicy;
import io.jaiclaw.mcp.client.McpServerConnectionListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Bootstraps config-driven MCP server connections on application startup.
 * Reads entries from {@code jaiclaw.mcp-servers.*}, creates transport providers
 * and registers them into the {@link McpServerRegistry}.
 *
 * <p>Since 1.5.0 (moved to {@code jaiclaw-mcp-client}, same package):
 * <ul>
 *   <li>each successful connection is announced to every
 *       {@link McpServerConnectionListener} — this is how remote tools reach the
 *       agent's {@code ToolRegistry};</li>
 *   <li>a server that is down at startup is retried in the background with
 *       exponential backoff (see {@link McpReconnectPolicy}). Startup never fails
 *       because of an unreachable MCP server;</li>
 *   <li>a connection that drops after a successful connect (an SSE stream that
 *       ends or fails — see {@link McpConnectionLossAware}) goes through the same
 *       connect + backoff path: the dead provider is closed, a new one is created,
 *       registered in the {@link McpServerRegistry} and announced to the listeners
 *       again (which replace the server's tools). Until then, calls through the old
 *       provider return {@code "MCP server '<name>' is reconnecting"}. With
 *       {@code jaiclaw.mcp-client.reconnect.enabled=false} a dropped server stays down.</li>
 * </ul>
 * Security (1.5.0): each connection is wrapped in an {@link AllowListMcpToolProvider}
 * enforcing the entry's {@code tools} allow-list (empty = nothing, {@code ["*"]} = all)
 * and registered with {@link McpServerRegistry#registerClient}, which keeps it off the
 * gateway's {@code /mcp/{server}} routes unless {@code expose-via-gateway: true}.
 *
 * <p>The legacy {@code (JaiClawProperties, McpServerRegistry)} constructor keeps the
 * pre-1.5.0 behaviour: one attempt, WARN on failure, no listeners.
 */
public class McpServerConfigBootstrap implements SmartInitializingSingleton, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(McpServerConfigBootstrap.class);

    private final Map<String, McpServerEntry> servers;
    private final McpServerRegistry registry;
    private final List<McpServerConnectionListener> listeners;
    private final McpReconnectPolicy reconnectPolicy;
    private final McpProviderFactory providerFactory;
    private final List<McpToolProvider> createdProviders = new CopyOnWriteArrayList<>();
    /** Servers with a reconnect loop in flight after a dropped connection (one loop per server). */
    private final Set<String> reconnecting = ConcurrentHashMap.newKeySet();

    private volatile ScheduledExecutorService retryExecutor;
    private volatile boolean shuttingDown;

    /** Pre-1.5.0 constructor: single attempt per server, no listeners, no retry. */
    public McpServerConfigBootstrap(JaiClawProperties properties, McpServerRegistry registry) {
        this(serversOf(properties), registry, List.of(), McpReconnectPolicy.DISABLED,
                McpTransportFactory::create);
    }

    public McpServerConfigBootstrap(Map<String, McpServerEntry> servers,
                                    McpServerRegistry registry,
                                    List<McpServerConnectionListener> listeners,
                                    McpReconnectPolicy reconnectPolicy,
                                    McpProviderFactory providerFactory) {
        this.servers = servers == null ? Map.of() : new LinkedHashMap<>(servers);
        this.registry = registry;
        this.listeners = listeners == null ? List.of() : List.copyOf(listeners);
        this.reconnectPolicy = reconnectPolicy == null ? McpReconnectPolicy.DISABLED : reconnectPolicy;
        this.providerFactory = providerFactory == null ? McpTransportFactory::create : providerFactory;
    }

    private static Map<String, McpServerEntry> serversOf(JaiClawProperties properties) {
        if (properties == null) return Map.of();
        McpServerProperties mcp = properties.mcpServers();
        return mcp == null ? Map.of() : mcp.servers();
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (servers.isEmpty()) {
            return;
        }

        for (Map.Entry<String, McpServerEntry> entry : servers.entrySet()) {
            String name = entry.getKey();
            McpServerEntry config = entry.getValue();

            if (config == null || !config.enabled()) {
                log.debug("Skipping disabled MCP server: {}", name);
                continue;
            }
            if (Boolean.TRUE.equals(config.exposeViaGateway()) && config.tools().isEmpty()) {
                log.warn("MCP server '{}' has expose-via-gateway=true but no tools allow-list — the gateway "
                        + "route /mcp/{} lists no tools. Set jaiclaw.mcp-servers.{}.tools (or [\"*\"])",
                        name, name, name);
            }

            if (tryConnect(name, config, 1) == Outcome.RETRYABLE_FAILURE) {
                scheduleRetry(name, config, 1, reconnectPolicy.initialDelay());
            }
        }
    }

    private enum Outcome { CONNECTED, RETRYABLE_FAILURE, CONFIG_ERROR }

    private Outcome tryConnect(String name, McpServerEntry config, int attempt) {
        McpToolProvider provider;
        try {
            provider = AllowListMcpToolProvider.wrap(providerFactory.create(name, config), config);
        } catch (Exception e) {
            boolean configError = isConfigError(e);
            String retryNote = reconnectPolicy.enabled() && !configError
                    ? " — will retry in the background" : "";
            log.warn("Failed to connect to MCP server '{}' (type={}, attempt {}): {}{}",
                    name, config.type(), attempt, e.getMessage(), retryNote);
            return configError ? Outcome.CONFIG_ERROR : Outcome.RETRYABLE_FAILURE;
        }

        if (shuttingDown) {
            closeQuietly(provider);
            return Outcome.CONFIG_ERROR; // stop any retry loop
        }
        McpToolProvider previous = registry.get(name).orElse(null);
        createdProviders.add(provider);
        registry.registerClient(provider, Boolean.TRUE.equals(config.exposeViaGateway()));
        if (previous != null && previous != provider && createdProviders.remove(previous)) {
            closeQuietly(previous);
        }
        reconnecting.remove(name);
        log.info("Registered config-driven MCP server: {} (type={}, tools={})",
                name, config.type(), provider.getTools().size());
        if (provider instanceof McpConnectionLossAware lossAware) {
            lossAware.onConnectionLost(reason -> onConnectionLost(name, config, provider, reason));
        }

        for (McpServerConnectionListener listener : listeners) {
            try {
                listener.onConnected(name, config, provider);
            } catch (RuntimeException e) {
                log.warn("MCP connection listener {} failed for server '{}': {}",
                        listener.getClass().getSimpleName(), name, e.getMessage(), e);
            }
        }
        return Outcome.CONNECTED;
    }

    /**
     * A connection established earlier dropped. Re-runs the connect + backoff path for
     * the server; the dead provider stays registered (answering "reconnecting") until a
     * new one replaces it. Runs on the provider's reader thread, so it only schedules.
     */
    private void onConnectionLost(String name, McpServerEntry config, McpToolProvider lost, String reason) {
        if (shuttingDown) return;
        if (registry.get(name).orElse(null) != lost) {
            log.debug("Ignoring connection loss of a superseded provider for MCP server '{}'", name);
            return;
        }
        if (!reconnectPolicy.enabled()) {
            log.warn("MCP server '{}' disconnected ({}) and jaiclaw.mcp-client.reconnect.enabled=false — "
                    + "its tools stay unavailable until restart", name, reason);
            return;
        }
        if (!reconnecting.add(name)) {
            return; // a reconnect loop is already running for this server
        }
        log.warn("MCP server '{}' disconnected ({}) — reconnecting in {}", name, reason,
                reconnectPolicy.initialDelay());
        try {
            executor().execute(() -> closeQuietly(lost));
        } catch (java.util.concurrent.RejectedExecutionException e) {
            return; // shutting down
        }
        scheduleRetry(name, config, 0, reconnectPolicy.initialDelay());
    }

    private static void closeQuietly(McpToolProvider provider) {
        if (provider instanceof DisposableBean disposable) {
            try {
                disposable.destroy();
            } catch (Exception e) {
                log.debug("Error closing MCP provider '{}': {}", provider.getServerName(), e.getMessage());
            }
        }
    }

    /**
     * Misconfiguration (missing url/command, unknown type) will never succeed on
     * retry, so it is not retried.
     */
    private static boolean isConfigError(Exception e) {
        return e instanceof IllegalArgumentException;
    }

    private void scheduleRetry(String name, McpServerEntry config, int attemptsSoFar, Duration delay) {
        if (!reconnectPolicy.enabled() || shuttingDown) return;
        if (reconnectPolicy.maxAttempts() > 0 && attemptsSoFar >= reconnectPolicy.maxAttempts()) {
            log.warn("Giving up on MCP server '{}' after {} attempts", name, attemptsSoFar);
            reconnecting.remove(name);
            return;
        }
        executor().schedule(() -> {
            if (shuttingDown) return;
            int attempt = attemptsSoFar + 1;
            Outcome outcome;
            try {
                outcome = tryConnect(name, config, attempt);
            } catch (RuntimeException e) {
                log.warn("Unexpected error reconnecting MCP server '{}': {}", name, e.getMessage(), e);
                outcome = Outcome.RETRYABLE_FAILURE;
            }
            if (outcome == Outcome.CONNECTED) {
                log.info("MCP server '{}' connected after {} attempts", name, attempt);
            } else if (outcome == Outcome.RETRYABLE_FAILURE) {
                scheduleRetry(name, config, attempt, reconnectPolicy.nextDelay(delay));
            } else {
                reconnecting.remove(name);
            }
        }, delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    private ScheduledExecutorService executor() {
        ScheduledExecutorService ex = retryExecutor;
        if (ex == null) {
            synchronized (this) {
                ex = retryExecutor;
                if (ex == null) {
                    ex = Executors.newSingleThreadScheduledExecutor(r -> {
                        Thread t = new Thread(r, "mcp-client-reconnect");
                        t.setDaemon(true);
                        return t;
                    });
                    retryExecutor = ex;
                }
            }
        }
        return ex;
    }

    /** Server names that were connected and registered by this bootstrap. */
    public List<String> connectedServers() {
        List<String> names = new ArrayList<>();
        createdProviders.forEach(p -> names.add(p.getServerName()));
        return names;
    }

    @Override
    public void destroy() {
        shuttingDown = true;
        ScheduledExecutorService ex = retryExecutor;
        if (ex != null) {
            ex.shutdownNow();
        }
        for (McpToolProvider provider : createdProviders) {
            closeQuietly(provider);
        }
        createdProviders.clear();
        reconnecting.clear();
    }
}
