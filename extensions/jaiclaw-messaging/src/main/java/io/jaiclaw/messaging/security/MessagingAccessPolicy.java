package io.jaiclaw.messaging.security;

import io.jaiclaw.core.model.Session;
import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.messaging.config.MessagingMcpProperties;
import io.jaiclaw.messaging.config.MessagingMcpProperties.TenantScope;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * The authorisation rules of the messaging MCP server, in one place.
 *
 * <ul>
 *   <li>Role gates — a blank role means any authenticated principal.</li>
 *   <li>Channel scope — single-tenant mode uses the global allow-list, multi-tenant mode
 *       only the caller's tenant entry (no global fallback).</li>
 *   <li>Session ownership — a session belongs to a caller when it was opened by
 *       {@code agent_chat} for that principal: account segment {@value #MCP_ACCOUNT_ID},
 *       peer segment {@link #mcpPeerId(String)}.</li>
 * </ul>
 */
public class MessagingAccessPolicy {

    /** Account segment of every session the messaging MCP server opens. */
    public static final String MCP_ACCOUNT_ID = "mcp";

    private static final String ROLE_PREFIX = "ROLE_";

    private final MessagingMcpProperties properties;
    private final TenantGuard tenantGuard;

    public MessagingAccessPolicy(MessagingMcpProperties properties, TenantGuard tenantGuard) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.tenantGuard = Objects.requireNonNull(tenantGuard, "tenantGuard");
    }

    public boolean isMultiTenant() {
        return tenantGuard.isMultiTenant();
    }

    /**
     * The tenant the call runs for: required in multi-tenant mode (throws
     * {@link IllegalStateException} when absent), possibly {@code null} in single mode.
     */
    public String effectiveTenantId() {
        return tenantGuard.requireTenantIfMulti();
    }

    /** True when the caller holds {@code role}, or {@code role} is blank. */
    public boolean hasRole(MessagingCaller caller, String role) {
        if (caller == null) return false;
        if (role == null || role.isBlank()) return true;
        String bare = role.startsWith(ROLE_PREFIX) ? role.substring(ROLE_PREFIX.length()) : role;
        for (String authority : caller.authorities()) {
            if (authority.equals(role) || authority.equals(bare) || authority.equals(ROLE_PREFIX + bare)) {
                return true;
            }
        }
        return false;
    }

    public boolean canSend(MessagingCaller caller) {
        return hasRole(caller, properties.sendRole());
    }

    public boolean canReadAllSessions(MessagingCaller caller) {
        return hasRole(caller, properties.readRole());
    }

    public boolean canChat(MessagingCaller caller) {
        return hasRole(caller, properties.chatRole());
    }

    /** The channels and recipients the given tenant may send to. */
    public TenantScope scopeFor(String tenantId) {
        if (!tenantGuard.isMultiTenant()) {
            return properties.singleTenantScope();
        }
        if (tenantId == null) {
            return TenantScope.none();
        }
        TenantScope scope = properties.tenants().get(tenantId);
        return scope == null ? TenantScope.none() : scope;
    }

    /**
     * True when {@code session} may be shown to {@code caller}: same tenant (multi-tenant
     * mode), and either the caller holds the read role or opened the session itself.
     */
    public boolean canRead(MessagingCaller caller, Session session, String tenantId) {
        if (caller == null || session == null) return false;
        if (tenantGuard.isMultiTenant()
                && (tenantId == null || !tenantId.equals(session.tenantId()))) {
            return false;
        }
        return canReadAllSessions(caller) || ownsSession(caller, session);
    }

    /** True when {@code session} was opened through {@code agent_chat} by this principal. */
    public boolean ownsSession(MessagingCaller caller, Session session) {
        if (caller == null || session == null || session.sessionKey() == null) return false;
        String[] parts = session.sessionKey().split(":", 4);
        return parts.length == 4
                && MCP_ACCOUNT_ID.equals(parts[2])
                && mcpPeerId(caller.principal()).equals(parts[3]);
    }

    /**
     * The peer id under which a principal's MCP sessions are stored. URL-encoding is
     * injective and removes {@code ':'}, so two principals can never share a session and
     * a principal name cannot forge the session-key structure.
     */
    public static String mcpPeerId(String principal) {
        return "mcp-" + URLEncoder.encode(principal, StandardCharsets.UTF_8);
    }
}
