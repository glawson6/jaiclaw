package io.jaiclaw.mcp.client;

import io.jaiclaw.config.McpServerProperties.McpServerEntry;
import io.jaiclaw.core.mcp.McpToolDefinition;
import io.jaiclaw.core.mcp.McpToolProvider;
import io.jaiclaw.core.mcp.McpToolResult;
import io.jaiclaw.core.tenant.TenantContext;
import io.jaiclaw.core.tenant.TenantContextHolder;
import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.core.tool.ToolCallback;
import io.jaiclaw.core.tool.ToolContext;
import io.jaiclaw.core.tool.ToolDefinition;
import io.jaiclaw.core.tool.ToolProfile;
import io.jaiclaw.core.tool.ToolResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Exposes one tool of a remote MCP server as a JaiClaw agent {@link ToolCallback}.
 *
 * <p>The definition (description, JSON input schema) comes from the server's
 * {@code tools/list}; the description is passed through
 * {@link McpToolText#sanitizeDescription} (invisible characters stripped, length
 * capped) because it is model context chosen by the remote server.
 * {@link #execute} sends {@code tools/call} through the {@link McpToolProvider}.
 * A remote result flagged {@code isError} becomes a {@link ToolResult.Error}
 * carrying the remote message, so the LLM sees the failure rather than a success
 * containing an error string. A local exception becomes a generic error — its
 * message is logged, never shown to the model.
 *
 * <p><b>Multi-tenancy.</b> When the {@link TenantGuard} reports multi-tenant mode,
 * a call is allowed only for a tenant listed in the server's {@code tenants}
 * (or when that list holds {@code "*"}); everything else gets
 * {@code "... is not available for this tenant"}. In single-tenant mode — or when
 * no {@code TenantGuard} is available — {@code tenants} is ignored.
 *
 * <p>The local tool name may differ from the remote one by a configured prefix
 * ({@code jaiclaw.mcp-servers.<name>.tool-prefix}); calls always use the remote name.
 */
public final class RemoteMcpToolCallback implements ToolCallback {

    private static final Logger log = LoggerFactory.getLogger(RemoteMcpToolCallback.class);

    /** Section used for every bridged remote MCP tool. */
    public static final String SECTION = "mcp";

    /** Profiles a bridged tool is available in when none are configured. FULL always applies. */
    public static final Set<ToolProfile> DEFAULT_PROFILES = Set.of(ToolProfile.CODING);

    private static final String EMPTY_SCHEMA = "{\"type\":\"object\",\"properties\":{}}";

    private final McpToolProvider provider;
    private final String remoteToolName;
    private final ToolDefinition definition;
    private final List<String> tenants;
    private final Supplier<TenantGuard> tenantGuard;

    public RemoteMcpToolCallback(McpToolProvider provider, McpToolDefinition remoteTool) {
        this(builder().provider(provider).remoteTool(remoteTool));
    }

    /**
     * @param provider   connected provider for the remote server
     * @param remoteTool tool as listed by the server
     * @param localName  name the LLM sees (remote name plus optional prefix)
     * @param profiles   tool profiles; null/empty means {@link #DEFAULT_PROFILES}
     */
    public RemoteMcpToolCallback(McpToolProvider provider, McpToolDefinition remoteTool,
                                 String localName, Set<ToolProfile> profiles) {
        this(builder().provider(provider).remoteTool(remoteTool).localName(localName).profiles(profiles));
    }

    private RemoteMcpToolCallback(Builder b) {
        McpToolProvider provider = b.provider;
        McpToolDefinition remoteTool = b.remoteTool;
        if (provider == null) throw new IllegalArgumentException("provider must not be null");
        if (remoteTool == null || remoteTool.name() == null || remoteTool.name().isBlank()) {
            throw new IllegalArgumentException("remote tool must have a name");
        }
        this.provider = provider;
        this.remoteToolName = remoteTool.name();
        this.tenants = b.tenants == null ? List.of() : List.copyOf(b.tenants);
        this.tenantGuard = b.tenantGuard == null ? () -> null : b.tenantGuard;
        String name = (b.localName == null || b.localName.isBlank()) ? remoteTool.name() : b.localName;
        String sanitized = McpToolText.sanitizeDescription(remoteTool.description());
        String description = sanitized.isBlank()
                ? "Remote MCP tool '" + remoteTool.name() + "' on server '" + provider.getServerName() + "'"
                : sanitized;
        String schema = (remoteTool.inputSchema() == null || remoteTool.inputSchema().isBlank())
                ? EMPTY_SCHEMA : remoteTool.inputSchema();
        this.definition = new ToolDefinition(
                name, description, SECTION, schema,
                (b.profiles == null || b.profiles.isEmpty()) ? DEFAULT_PROFILES : b.profiles,
                false,
                Set.of(provider.getServerName(), SECTION),
                ToolDefinition.SOURCE_MCP);
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public ToolDefinition definition() {
        return definition;
    }

    @Override
    public ToolResult execute(Map<String, Object> parameters, ToolContext context) {
        TenantGuard guard = tenantGuard.get();
        if (guard != null && guard.isMultiTenant()) {
            String tenantId = currentTenantId(guard);
            if (!allowsTenant(tenantId)) {
                log.debug("Refusing remote MCP tool '{}' on server '{}' for tenant '{}' (not in tenants)",
                        definition.name(), provider.getServerName(), tenantId);
                return new ToolResult.Error("Remote MCP tool '" + definition.name()
                        + "' is not available for this tenant");
            }
        }

        McpToolResult result;
        try {
            // Forwarded as-is to the provider SPI; the remote transports do not read it.
            TenantContext tenant = TenantContextHolder.get();
            result = provider.execute(remoteToolName, parameters == null ? Map.of() : parameters, tenant);
        } catch (RuntimeException e) {
            log.warn("Remote MCP tool '{}' on server '{}' failed", remoteToolName, provider.getServerName(), e);
            return new ToolResult.Error("remote MCP tool '" + definition.name() + "' failed", e);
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

    private boolean allowsTenant(String tenantId) {
        return tenants.contains(McpServerEntry.WILDCARD)
                || (tenantId != null && tenants.contains(tenantId));
    }

    private static String currentTenantId(TenantGuard guard) {
        try {
            return guard.requireTenantIfMulti();
        } catch (IllegalStateException e) {
            return null; // multi-tenant with no tenant context — only "*" admits it
        }
    }

    /** The MCP server this tool belongs to. */
    public String serverName() {
        return provider.getServerName();
    }

    /** The tool's name on the remote server (without any local prefix). */
    public String remoteToolName() {
        return remoteToolName;
    }

    /** Tenants allowed to call this tool in multi-tenant mode. */
    public List<String> tenants() {
        return tenants;
    }

    @Override
    public String toString() {
        return "RemoteMcpToolCallback[" + definition.name() + " -> "
                + provider.getServerName() + "/" + remoteToolName + "]";
    }

    /** Builder for {@link RemoteMcpToolCallback}; {@code provider} and {@code remoteTool} are required. */
    public static final class Builder {
        private McpToolProvider provider;
        private McpToolDefinition remoteTool;
        private String localName;
        private Set<ToolProfile> profiles;
        private List<String> tenants;
        private Supplier<TenantGuard> tenantGuard;

        private Builder() {}

        public Builder provider(McpToolProvider provider) { this.provider = provider; return this; }

        public Builder remoteTool(McpToolDefinition remoteTool) { this.remoteTool = remoteTool; return this; }

        /** Name the LLM sees; null/blank = the remote name. */
        public Builder localName(String localName) { this.localName = localName; return this; }

        /** Tool profiles; null/empty = {@link #DEFAULT_PROFILES}. */
        public Builder profiles(Set<ToolProfile> profiles) { this.profiles = profiles; return this; }

        /** Tenant allow-list applied in multi-tenant mode ({@code "*"} = every tenant). */
        public Builder tenants(List<String> tenants) { this.tenants = tenants; return this; }

        /** Source of the {@link TenantGuard}; may supply null (treated as single-tenant). */
        public Builder tenantGuard(Supplier<TenantGuard> tenantGuard) { this.tenantGuard = tenantGuard; return this; }

        public RemoteMcpToolCallback build() {
            return new RemoteMcpToolCallback(this);
        }
    }
}
