package io.jaiclaw.mcp.client;

import io.jaiclaw.config.McpServerProperties.McpServerEntry;
import io.jaiclaw.core.mcp.McpToolDefinition;
import io.jaiclaw.core.mcp.McpToolProvider;
import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.core.tool.ToolCallback;
import io.jaiclaw.core.tool.ToolProfile;
import io.jaiclaw.tools.ToolRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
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
 *       false keeps the server connected without showing its tools to the local LLM;</li>
 *   <li>{@code tools} — allow-list of exact remote tool names. <b>Required</b> when
 *       {@code expose-to-agent=true}: an empty list bridges nothing (one WARN);
 *       {@code ["*"]} is the explicit opt-in to every tool;</li>
 *   <li>{@code tool-prefix} — prepended to the local name, e.g. {@code calendar_};</li>
 *   <li>{@code profiles} — tool profiles the bridged tools join; empty = the
 *       configured default ({@code jaiclaw.mcp-client.default-tool-profiles},
 *       {@code [coding]} by default);</li>
 *   <li>{@code tenants} — tenants allowed to call the tools in multi-tenant mode.</li>
 * </ul>
 *
 * <p>Remote tool names and the final local name must match
 * {@link McpToolText#TOOL_NAME}; others are skipped with a WARN. Descriptions are
 * sanitised by {@link RemoteMcpToolCallback}.
 *
 * <p>A local name already taken by a tool that is not from the same server is
 * left alone (WARN) — a remote server can never shadow a built-in or plugin tool.
 * On reconnect, the server's previously registered tools are replaced; a tool
 * whose definition (name + description + input schema, SHA-256) changed since it
 * was last bridged is still registered but logged at WARN — the allow-list already
 * keeps new names out, this surfaces a server that rewrites what an allowed tool says.
 */
public class RemoteMcpToolRegistrar implements McpServerConnectionListener {

    private static final Logger log = LoggerFactory.getLogger(RemoteMcpToolRegistrar.class);

    private final Supplier<ToolRegistry> toolRegistry;
    private final Set<ToolProfile> defaultProfiles;
    private final Supplier<TenantGuard> tenantGuard;
    private final Map<String, Set<String>> registeredByServer = new ConcurrentHashMap<>();
    /** server name -> (remote tool name -> fingerprint) of the tools bridged last time. */
    private final Map<String, Map<String, String>> fingerprintsByServer = new ConcurrentHashMap<>();
    private final Set<String> tenantWarned = ConcurrentHashMap.newKeySet();

    public RemoteMcpToolRegistrar(ToolRegistry toolRegistry) {
        this(() -> toolRegistry, RemoteMcpToolCallback.DEFAULT_PROFILES);
    }

    /**
     * @param toolRegistry    supplier of the registry; may return null (bridge becomes a no-op)
     * @param defaultProfiles profiles used when a server configures none
     */
    public RemoteMcpToolRegistrar(Supplier<ToolRegistry> toolRegistry, Set<ToolProfile> defaultProfiles) {
        this(toolRegistry, defaultProfiles, () -> null);
    }

    /**
     * @param toolRegistry    supplier of the registry; may return null (bridge becomes a no-op)
     * @param defaultProfiles profiles used when a server configures none
     * @param tenantGuard     supplier of the {@link TenantGuard}; may return null (single-tenant)
     */
    public RemoteMcpToolRegistrar(Supplier<ToolRegistry> toolRegistry, Set<ToolProfile> defaultProfiles,
                                  Supplier<TenantGuard> tenantGuard) {
        this.toolRegistry = toolRegistry;
        this.defaultProfiles = (defaultProfiles == null || defaultProfiles.isEmpty())
                ? RemoteMcpToolCallback.DEFAULT_PROFILES : Set.copyOf(defaultProfiles);
        this.tenantGuard = tenantGuard == null ? () -> null : tenantGuard;
    }

    @Override
    public synchronized void onConnected(String serverName, McpServerEntry config, McpToolProvider provider) {
        if (config == null || !Boolean.TRUE.equals(config.exposeToAgent())) {
            log.info("MCP server '{}' connected; tools not exposed to the agent (expose-to-agent=false)", serverName);
            return;
        }
        ToolRegistry registry = toolRegistry.get();
        if (registry == null) {
            log.debug("No ToolRegistry available — MCP server '{}' tools not bridged to the agent", serverName);
            return;
        }

        unregisterServer(registry, serverName);

        if (config.tools().isEmpty()) {
            log.warn("MCP server '{}' has expose-to-agent=true but no tools allow-list — no tools bridged. "
                            + "List the remote tools to expose under jaiclaw.mcp-servers.{}.tools, "
                            + "or set tools: [\"*\"] to expose every tool the server offers",
                    serverName, serverName);
            registeredByServer.put(serverName, Set.of());
            return;
        }
        warnIfNoTenants(serverName, config);

        String prefix = config.toolPrefix() == null ? "" : config.toolPrefix();
        Set<ToolProfile> profiles = resolveProfiles(serverName, config);
        Map<String, String> previousFingerprints = fingerprintsByServer.getOrDefault(serverName, Map.of());
        Map<String, String> fingerprints = new LinkedHashMap<>();

        Set<String> registered = new LinkedHashSet<>();
        Set<String> seenRemote = new LinkedHashSet<>();
        for (McpToolDefinition remote : provider.getTools()) {
            if (remote == null) continue;
            String remoteName = remote.name();
            if (!McpToolText.isValidToolName(remoteName)) {
                log.warn("Skipping remote MCP tool from server '{}': invalid tool name '{}' (must match {})",
                        serverName, printable(remoteName), McpToolText.TOOL_NAME.pattern());
                continue;
            }
            seenRemote.add(remoteName);
            if (!config.allowsTool(remoteName)) {
                continue;
            }
            String localName = prefix + remoteName;
            if (!McpToolText.isValidToolName(localName)) {
                log.warn("Skipping remote MCP tool '{}' from server '{}': local tool name '{}' is invalid "
                                + "(must match {}) — check jaiclaw.mcp-servers.{}.tool-prefix",
                        remoteName, serverName, printable(localName), McpToolText.TOOL_NAME.pattern(), serverName);
                continue;
            }
            Optional<ToolCallback> existing = registry.resolve(localName);
            if (existing.isPresent() && !isFromServer(existing.get(), serverName)) {
                log.warn("Skipping remote MCP tool '{}' from server '{}': local tool name '{}' is already "
                                + "registered by {} — set jaiclaw.mcp-servers.{}.tool-prefix to disambiguate",
                        remoteName, serverName, localName, existing.get().getClass().getName(), serverName);
                continue;
            }

            String fingerprint = McpToolText.fingerprint(remoteName, remote.description(), remote.inputSchema());
            String previous = previousFingerprints.get(remoteName);
            if (previous != null && !previous.equals(fingerprint)) {
                log.warn("MCP server '{}' changed the definition of tool '{}' (description or input schema) "
                        + "since it was last bridged — still registered; review the server", serverName, remoteName);
            }
            fingerprints.put(remoteName, fingerprint);

            registry.register(RemoteMcpToolCallback.builder()
                    .provider(provider)
                    .remoteTool(remote)
                    .localName(localName)
                    .profiles(profiles)
                    .tenants(config.tenants())
                    .tenantGuard(tenantGuard)
                    .build());
            registered.add(localName);
        }

        List<String> missing = new ArrayList<>(config.tools());
        missing.remove(McpServerEntry.WILDCARD);
        missing.removeAll(seenRemote);
        if (!missing.isEmpty()) {
            log.warn("MCP server '{}' allow-list names not offered by the server: {}", serverName, missing);
        }

        registeredByServer.put(serverName, registered);
        Map<String, String> merged = new LinkedHashMap<>(previousFingerprints);
        merged.putAll(fingerprints);
        fingerprintsByServer.put(serverName, merged);
        log.info("Bridged {} tool(s) from MCP server '{}' into the agent ToolRegistry: {}",
                registered.size(), serverName, registered);
    }

    private void warnIfNoTenants(String serverName, McpServerEntry config) {
        TenantGuard guard = tenantGuard.get();
        if (guard != null && guard.isMultiTenant() && config.tenants().isEmpty()
                && tenantWarned.add(serverName)) {
            log.warn("MCP server '{}' is exposed to the agent in multi-tenant mode but lists no tenants — "
                            + "its tools will be refused for every tenant. Set jaiclaw.mcp-servers.{}.tenants "
                            + "(or [\"*\"] to share the server and its credential with all tenants)",
                    serverName, serverName);
        }
    }

    /** Quotes control characters so a hostile name cannot forge log lines. */
    private static String printable(String s) {
        if (s == null) return "null";
        String cut = s.length() > 80 ? s.substring(0, 80) + "..." : s;
        StringBuilder out = new StringBuilder(cut.length());
        cut.codePoints().forEach(cp -> {
            if (Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT) {
                out.append(String.format("\\u%04x", cp));
            } else {
                out.appendCodePoint(cp);
            }
        });
        return out.toString();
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
