package io.jaiclaw.mcp.client;

import io.jaiclaw.core.mcp.McpToolDefinition;
import io.jaiclaw.core.mcp.McpToolProvider;
import io.jaiclaw.core.mcp.McpToolResult;
import io.jaiclaw.core.tenant.TenantContextHolder;
import io.jaiclaw.core.tool.ToolCallback;
import io.jaiclaw.core.tool.ToolContext;
import io.jaiclaw.core.tool.ToolDefinition;
import io.jaiclaw.core.tool.ToolProfile;
import io.jaiclaw.core.tool.ToolResult;

import java.util.Map;
import java.util.Set;

/**
 * Exposes one tool of a remote MCP server as a JaiClaw agent {@link ToolCallback}.
 *
 * <p>The definition (description, JSON input schema) comes from the server's
 * {@code tools/list}; {@link #execute} sends {@code tools/call} through the
 * {@link McpToolProvider}. A remote result flagged {@code isError} becomes a
 * {@link ToolResult.Error} carrying the remote message, so the LLM sees the
 * failure rather than a success containing an error string.
 *
 * <p>The local tool name may differ from the remote one by a configured prefix
 * ({@code jaiclaw.mcp-servers.<name>.tool-prefix}); calls always use the remote name.
 */
public final class RemoteMcpToolCallback implements ToolCallback {

    /** Section used for every bridged remote MCP tool. */
    public static final String SECTION = "mcp";

    /** Profiles a bridged tool is available in when none are configured. FULL always applies. */
    public static final Set<ToolProfile> DEFAULT_PROFILES = Set.of(ToolProfile.CODING, ToolProfile.MESSAGING);

    private static final String EMPTY_SCHEMA = "{\"type\":\"object\",\"properties\":{}}";

    private final McpToolProvider provider;
    private final String remoteToolName;
    private final ToolDefinition definition;

    public RemoteMcpToolCallback(McpToolProvider provider, McpToolDefinition remoteTool) {
        this(provider, remoteTool, remoteTool.name(), DEFAULT_PROFILES);
    }

    /**
     * @param provider   connected provider for the remote server
     * @param remoteTool tool as listed by the server
     * @param localName  name the LLM sees (remote name plus optional prefix)
     * @param profiles   tool profiles; null/empty means {@link #DEFAULT_PROFILES}
     */
    public RemoteMcpToolCallback(McpToolProvider provider, McpToolDefinition remoteTool,
                                 String localName, Set<ToolProfile> profiles) {
        if (provider == null) throw new IllegalArgumentException("provider must not be null");
        if (remoteTool == null || remoteTool.name() == null || remoteTool.name().isBlank()) {
            throw new IllegalArgumentException("remote tool must have a name");
        }
        this.provider = provider;
        this.remoteToolName = remoteTool.name();
        String name = (localName == null || localName.isBlank()) ? remoteTool.name() : localName;
        String description = (remoteTool.description() == null || remoteTool.description().isBlank())
                ? "Remote MCP tool '" + remoteTool.name() + "' on server '" + provider.getServerName() + "'"
                : remoteTool.description();
        String schema = (remoteTool.inputSchema() == null || remoteTool.inputSchema().isBlank())
                ? EMPTY_SCHEMA : remoteTool.inputSchema();
        this.definition = new ToolDefinition(
                name, description, SECTION, schema,
                (profiles == null || profiles.isEmpty()) ? DEFAULT_PROFILES : profiles,
                false,
                Set.of(provider.getServerName(), SECTION),
                ToolDefinition.SOURCE_MCP);
    }

    @Override
    public ToolDefinition definition() {
        return definition;
    }

    @Override
    public ToolResult execute(Map<String, Object> parameters, ToolContext context) {
        McpToolResult result;
        try {
            result = provider.execute(remoteToolName, parameters == null ? Map.of() : parameters,
                    TenantContextHolder.get());
        } catch (RuntimeException e) {
            return new ToolResult.Error("Remote MCP tool '" + remoteToolName + "' on server '"
                    + provider.getServerName() + "' failed: " + e.getMessage(), e);
        }
        if (result == null) {
            return new ToolResult.Error("Remote MCP tool '" + remoteToolName + "' returned no result");
        }
        if (result.isError()) {
            String msg = result.content();
            return new ToolResult.Error(msg == null || msg.isBlank()
                    ? "Remote MCP tool '" + remoteToolName + "' reported an error" : msg);
        }
        return new ToolResult.Success(result.content() == null ? "" : result.content(),
                Map.of("mcpServer", provider.getServerName(), "mcpTool", remoteToolName));
    }

    /** The MCP server this tool belongs to. */
    public String serverName() {
        return provider.getServerName();
    }

    /** The tool's name on the remote server (without any local prefix). */
    public String remoteToolName() {
        return remoteToolName;
    }

    @Override
    public String toString() {
        return "RemoteMcpToolCallback[" + definition.name() + " -> "
                + provider.getServerName() + "/" + remoteToolName + "]";
    }
}
