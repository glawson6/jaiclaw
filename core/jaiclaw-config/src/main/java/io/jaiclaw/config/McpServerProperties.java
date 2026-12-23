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
     * @param authToken     Bearer token for authentication (http only, nullable)
     * @param enabled       whether this server connection is active (default true)
     * @param toolPrefix    prefix prepended to each remote tool name when it is
     *                      registered as an agent tool, e.g. {@code calendar_}
     *                      (nullable — no prefix). Used by {@code jaiclaw-mcp-client}.
     * @param tools         allow-list of remote tool names (exact, un-prefixed) to
     *                      expose to the agent; empty means all tools
     * @param exposeToAgent whether this server's tools are registered in the agent's
     *                      {@code ToolRegistry} (default false — opt in per server, so
     *                      configuring a server never silently grows the LLM's tool
     *                      list). When false the server is still connected and
     *                      available to the gateway's MCP routing, but the local LLM
     *                      does not see its tools.
     * @param profiles      tool profiles the bridged tools are available in
     *                      (e.g. {@code [coding, messaging]}); empty means the
     *                      client module's default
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
            List<String> profiles
    ) {
        @org.springframework.boot.context.properties.bind.ConstructorBinding
        public McpServerEntry {
            if (args == null) args = List.of();
            if (enabled == null) enabled = Boolean.TRUE;
            if (toolPrefix == null) toolPrefix = "";
            if (tools == null) tools = List.of();
            if (exposeToAgent == null) exposeToAgent = Boolean.FALSE;
            if (profiles == null) profiles = List.of();
        }

        /**
         * Programmatic factory with the pre-1.5.0 seven fields; the agent-bridge
         * fields take their defaults (no prefix, all tools, not exposed to the
         * agent, default profiles). A static factory rather than a constructor
         * overload: the canonical constructor must stay the only public one, or
         * the Boot 4 record binder can pick the wrong constructor.
         */
        public static McpServerEntry of(String description, String type, String command, List<String> args,
                                        String url, String authToken, Boolean enabled) {
            return new McpServerEntry(description, type, command, args, url, authToken, enabled,
                    null, null, null, null);
        }
    }
}
