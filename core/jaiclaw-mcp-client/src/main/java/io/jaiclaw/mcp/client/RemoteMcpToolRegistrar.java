package io.jaiclaw.mcp.client;

import io.jaiclaw.config.McpServerProperties.McpServerEntry;
import io.jaiclaw.core.mcp.McpToolDefinition;
import io.jaiclaw.core.mcp.McpToolProvider;
import io.jaiclaw.core.tool.ToolCallback;
import io.jaiclaw.core.tool.ToolProfile;
import io.jaiclaw.tools.ToolRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Registers the tools of each connected {@code jaiclaw.mcp-servers.<name>} server
 * in the agent's {@link ToolRegistry} as {@link RemoteMcpToolCallback}s.
 *
 * <p>Per-server options (all optional):
 * <ul>
 *   <li>{@code expose-to-agent} (default false) — true registers the server's tools;
 *       false keeps the server connected (e.g. for gateway routing) without showing
 *       its tools to the local LLM;</li>
 *   <li>{@code tools} — allow-list of exact remote tool names; empty = all;</li>
 *   <li>{@code tool-prefix} — prepended to the local name, e.g. {@code calendar_};</li>
 *   <li>{@code profiles} — tool profiles the bridged tools join; empty = the
 *       configured default ({@code jaiclaw.mcp-client.default-tool-profiles}).</li>
 * </ul>
 *
 * <p>A local name already taken by a tool that is not from the same server is
 * left alone (WARN) — a remote server can never shadow a built-in or plugin tool.
 * On reconnect, the server's previously registered tools are replaced.
 */
public class RemoteMcpToolRegistrar implements McpServerConnectionListener {

    private static final Logger log = LoggerFactory.getLogger(RemoteMcpToolRegistrar.class);

    private final Supplier<ToolRegistry> toolRegistry;
    private final Set<ToolProfile> defaultProfiles;
    private final Map<String, Set<String>> registeredByServer = new ConcurrentHashMap<>();

    public RemoteMcpToolRegistrar(ToolRegistry toolRegistry) {
        this(() -> toolRegistry, RemoteMcpToolCallback.DEFAULT_PROFILES);
    }

    /**
     * @param toolRegistry    supplier of the registry; may return null (bridge becomes a no-op)
     * @param defaultProfiles profiles used when a server configures none
     */
    public RemoteMcpToolRegistrar(Supplier<ToolRegistry> toolRegistry, Set<ToolProfile> defaultProfiles) {
        this.toolRegistry = toolRegistry;
        this.defaultProfiles = (defaultProfiles == null || defaultProfiles.isEmpty())
                ? RemoteMcpToolCallback.DEFAULT_PROFILES : Set.copyOf(defaultProfiles);
    }

    @Override
    public synchronized void onConnected(String serverName, McpServerEntry config, McpToolProvider provider) {
        if (config != null && Boolean.FALSE.equals(config.exposeToAgent())) {
            log.info("MCP server '{}' connected; tools not exposed to the agent (expose-to-agent=false)", serverName);
            return;
        }
        ToolRegistry registry = toolRegistry.get();
        if (registry == null) {
            log.debug("No ToolRegistry available — MCP server '{}' tools not bridged to the agent", serverName);
            return;
        }

        unregisterServer(registry, serverName);

        String prefix = config == null || config.toolPrefix() == null ? "" : config.toolPrefix();
        Set<String> allow = config == null ? Set.of() : new LinkedHashSet<>(config.tools());
        Set<ToolProfile> profiles = resolveProfiles(serverName, config);

        Set<String> registered = new LinkedHashSet<>();
        Set<String> seenRemote = new LinkedHashSet<>();
        for (McpToolDefinition remote : provider.getTools()) {
            seenRemote.add(remote.name());
            if (!allow.isEmpty() && !allow.contains(remote.name())) {
                continue;
            }
            String localName = prefix + remote.name();
            Optional<ToolCallback> existing = registry.resolve(localName);
            if (existing.isPresent() && !isFromServer(existing.get(), serverName)) {
                log.warn("Skipping remote MCP tool '{}' from server '{}': local tool name '{}' is already "
                                + "registered by {} — set jaiclaw.mcp-servers.{}.tool-prefix to disambiguate",
                        remote.name(), serverName, localName, existing.get().getClass().getName(), serverName);
                continue;
            }
            registry.register(new RemoteMcpToolCallback(provider, remote, localName, profiles));
            registered.add(localName);
        }

        if (!allow.isEmpty()) {
            List<String> missing = new ArrayList<>(allow);
            missing.removeAll(seenRemote);
            if (!missing.isEmpty()) {
                log.warn("MCP server '{}' allow-list names not offered by the server: {}", serverName, missing);
            }
        }

        registeredByServer.put(serverName, registered);
        log.info("Bridged {} tool(s) from MCP server '{}' into the agent ToolRegistry: {}",
                registered.size(), serverName, registered);
    }

    /** Local tool names currently registered for {@code serverName}. */
    public Set<String> registeredTools(String serverName) {
        return Set.copyOf(registeredByServer.getOrDefault(serverName, Set.of()));
    }

    private void unregisterServer(ToolRegistry registry, String serverName) {
        Set<String> previous = registeredByServer.remove(serverName);
        if (previous == null) return;
        for (String name : previous) {
            registry.resolve(name)
                    .filter(tool -> isFromServer(tool, serverName))
                    .ifPresent(tool -> registry.unregister(name));
        }
    }

    private static boolean isFromServer(ToolCallback tool, String serverName) {
        return tool instanceof RemoteMcpToolCallback remote && remote.serverName().equals(serverName);
    }

    private Set<ToolProfile> resolveProfiles(String serverName, McpServerEntry config) {
        if (config == null || config.profiles() == null || config.profiles().isEmpty()) {
            return defaultProfiles;
        }
        Set<ToolProfile> out = EnumSet.noneOf(ToolProfile.class);
        for (String p : config.profiles()) {
            if (p == null || p.isBlank()) continue;
            try {
                out.add(ToolProfile.valueOf(p.trim().toUpperCase(Locale.ROOT).replace('-', '_')));
            } catch (IllegalArgumentException e) {
                log.warn("MCP server '{}': ignoring unknown tool profile '{}'", serverName, p);
            }
        }
        return out.isEmpty() ? defaultProfiles : out;
    }
}
