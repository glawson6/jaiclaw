package io.jaiclaw.config;

import java.util.List;
import java.util.Map;

/**
 * Configuration for external MCP server connections, bound from {@code jaiclaw.mcp-servers}.
 * Each entry maps a server name to its transport configuration.
 *
 * <p>Supported transport types:
 * <ul>
 *   <li>{@code stdio} — subprocess with JSON-RPC over stdin/stdout</li>
 *   <li>{@code sse} — Server-Sent Events connection</li>
 *   <li>{@code http} — Streamable HTTP transport</li>
 * </ul>
 */
public record McpServerProperties(Map<String, McpServerEntry> servers) {

    public static final McpServerProperties DEFAULT = new McpServerProperties(Map.of());

    public McpServerProperties {
        if (servers == null) servers = Map.of();
    }

    /**
     * Configuration for a single MCP server connection.
     *
     * @param description   human-readable description
     * @param type          transport type: "stdio", "sse", or "http"
     * @param command       command to execute (stdio only)
     * @param args          command arguments (stdio only)
     * @param url           endpoint URL (sse/http only)
     * @param authToken     Bearer token for authentication (http and sse, nullable) —
     *                      sent as {@code Authorization: Bearer <token>} on every request
     * @param enabled       whether this server connection is active (default true)
     * @param toolPrefix    prefix prepended to each remote tool name when it is
     *                      registered as an agent tool, e.g. {@code calendar_}
     *                      (nullable — no prefix). Used by {@code jaiclaw-mcp-client}.
     * @param tools         allow-list of remote tool names (exact, un-prefixed) that
     *                      are exposed anywhere — to the agent bridge and to the
     *                      gateway route. <b>Empty exposes nothing</b> (since 1.5.0);
     *                      {@code ["*"]} is the explicit opt-in to every tool the
     *                      server offers
     * @param exposeToAgent whether this server's tools are registered in the agent's
     *                      {@code ToolRegistry} (default false — opt in per server, so
     *                      configuring a server never silently grows the LLM's tool
     *                      list). When false the server is still connected and
     *                      available to the gateway's MCP routing, but the local LLM
     *                      does not see its tools.
     * @param profiles      tool profiles the bridged tools are available in
     *                      (e.g. {@code [coding, messaging]}); empty means the
     *                      client module's default
     * @param tenants       tenant ids allowed to call this server's bridged agent tools
     *                      when {@code jaiclaw.tenant.mode=multi}; {@code ["*"]} = every
     *                      tenant; empty (default) = no tenant. Ignored in single-tenant
     *                      mode. The server's credential is shared by every allowed tenant.
     * @param exposeViaGateway whether this client connection is reachable through the
     *                      gateway's {@code /mcp/{server}} routes (default false — a
     *                      configured remote server is a client of this app, not a
     *                      service it re-publishes). Locally hosted
     *                      {@code McpToolProvider} beans are unaffected.
     */
    public record McpServerEntry(
            String description,
            String type,
            String command,
            List<String> args,
            String url,
            String authToken,
            Boolean enabled,
            String toolPrefix,
            List<String> tools,
            Boolean exposeToAgent,
            List<String> profiles,
            List<String> tenants,
            Boolean exposeViaGateway
    ) {

        /** Wildcard accepted by {@link #tools()} and {@link #tenants()}. */
        public static final String WILDCARD = "*";

        @org.springframework.boot.context.properties.bind.ConstructorBinding
        public McpServerEntry {
            if (args == null) args = List.of();
            if (enabled == null) enabled = Boolean.TRUE;
            if (toolPrefix == null) toolPrefix = "";
            if (tools == null) tools = List.of();
            if (exposeToAgent == null) exposeToAgent = Boolean.FALSE;
            if (profiles == null) profiles = List.of();
            if (tenants == null) tenants = List.of();
            if (exposeViaGateway == null) exposeViaGateway = Boolean.FALSE;
        }

        /** True when {@link #tools()} contains the {@code "*"} wildcard. */
        public boolean allowsAllTools() {
            return tools.contains(WILDCARD);
        }

        /** True when the remote tool {@code name} passes the {@link #tools()} allow-list. */
        public boolean allowsTool(String name) {
            return name != null && (allowsAllTools() || tools.contains(name));
        }

        /** True when {@code tenantId} is listed in {@link #tenants()} or the list has {@code "*"}. */
        public boolean allowsTenant(String tenantId) {
            return tenants.contains(WILDCARD) || (tenantId != null && tenants.contains(tenantId));
        }

        /**
         * Programmatic factory with the pre-1.5.0 seven fields; the agent-bridge
         * fields take their defaults (no prefix, no tools allow-listed, not exposed
         * to the agent or the gateway, default profiles, no tenants). A static factory rather than a constructor
         * overload: the canonical constructor must stay the only public one, or
         * the Boot 4 record binder can pick the wrong constructor.
         */
        public static McpServerEntry of(String description, String type, String command, List<String> args,
                                        String url, String authToken, Boolean enabled) {
            return new McpServerEntry(description, type, command, args, url, authToken, enabled,
                    null, null, null, null, null, null);
        }
    }
}
