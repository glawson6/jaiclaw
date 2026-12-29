package io.jaiclaw.messaging.config;

import io.jaiclaw.core.tool.ToolProfile;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Configuration for the messaging MCP server, bound from {@code jaiclaw.messaging.*}.
 *
 * <p>The server is off unless {@code jaiclaw.messaging.enabled=true}. Once on, every
 * rule below fails closed: nothing can be sent until a channel is allowed for the
 * caller's tenant, and nothing can be read by a caller who is not authenticated.
 *
 * <h2>Channel allow-list</h2>
 * <ul>
 *   <li><b>Single-tenant mode</b> — {@code allowed-channels} lists the channel ids MCP
 *       callers may send through. <b>Empty means none</b> (before 1.5.0 empty meant all).
 *       {@code allowed-peers} optionally narrows a channel to specific recipients:
 *       {@code allowed-peers.telegram: ["12345"]}. A channel with no entry there allows
 *       any recipient.</li>
 *   <li><b>Multi-tenant mode</b> — only {@code tenants.<tenantId>.allowed-channels} /
 *       {@code allowed-peers} apply. The global lists are <em>not</em> a fallback, because
 *       channel adapters are shared across tenants and a global entry would let one
 *       tenant message another tenant's users. A tenant with no entry may send nothing.</li>
 * </ul>
 *
 * <h2>Roles</h2>
 * A role matches a granted authority exactly or with the {@code ROLE_} prefix added or
 * removed. A <b>blank</b> role means "any authenticated principal" — never an anonymous one.
 *
 * @param enabled                   whether the messaging MCP server is registered
 * @param allowedChannels           single-tenant channel allow-list; empty = none
 * @param allowedPeers              single-tenant per-channel recipient allow-list; a
 *                                  channel without an entry allows any recipient
 * @param tenants                   multi-tenant allow-lists keyed by tenant id
 * @param maxRecipientsPerBroadcast safety limit for {@code broadcast_message} (default 50)
 * @param sendRole                  required for {@code send_message}, {@code broadcast_message},
 *                                  {@code agent_chat_async} and {@code agent_chat} with
 *                                  delivery (default {@code ROLE_MESSAGING_SENDER})
 * @param readRole                  lets a caller list and read <em>every</em> session in their
 *                                  tenant; without it a caller sees only the sessions it
 *                                  opened through {@code agent_chat}
 *                                  (default {@code ROLE_MESSAGING_READER})
 * @param chatRole                  required for {@code agent_chat} (default blank = any
 *                                  authenticated principal)
 * @param agentChatToolProfile      ceiling on the tool profile the agent runs under for
 *                                  {@code agent_chat} / {@code agent_chat_async}
 *                                  (default {@link ToolProfile#MINIMAL})
 * @param stdio                     the fixed local principal used by the standalone
 *                                  {@code --stdio} launcher, which has no security context
 */
public record MessagingMcpProperties(
        boolean enabled,
        List<String> allowedChannels,
        Map<String, List<String>> allowedPeers,
        Map<String, TenantScope> tenants,
        Integer maxRecipientsPerBroadcast,
        String sendRole,
        String readRole,
        String chatRole,
        ToolProfile agentChatToolProfile,
        Stdio stdio
) {
    public static final int DEFAULT_MAX_RECIPIENTS = 50;
    public static final String DEFAULT_SEND_ROLE = "ROLE_MESSAGING_SENDER";
    public static final String DEFAULT_READ_ROLE = "ROLE_MESSAGING_READER";

    public MessagingMcpProperties {
        allowedChannels = allowedChannels == null ? List.of() : List.copyOf(allowedChannels);
        allowedPeers = copyPeers(allowedPeers);
        tenants = tenants == null ? Map.of() : Map.copyOf(tenants);
        if (maxRecipientsPerBroadcast == null || maxRecipientsPerBroadcast <= 0) {
            maxRecipientsPerBroadcast = DEFAULT_MAX_RECIPIENTS;
        }
        // null = not configured → secure default; an explicit blank is kept and
        // means "any authenticated principal".
        if (sendRole == null) sendRole = DEFAULT_SEND_ROLE;
        if (readRole == null) readRole = DEFAULT_READ_ROLE;
        if (chatRole == null) chatRole = "";
        if (agentChatToolProfile == null) agentChatToolProfile = ToolProfile.MINIMAL;
        if (stdio == null) stdio = Stdio.defaults();
    }

    /** Server off, nothing allowed, secure role defaults. */
    public static MessagingMcpProperties defaults() {
        return new MessagingMcpProperties(false, null, null, null, null, null, null, null, null, null);
    }

    /** The allow-list that applies in single-tenant mode. */
    public TenantScope singleTenantScope() {
        return new TenantScope(allowedChannels, allowedPeers);
    }

    private static Map<String, List<String>> copyPeers(Map<String, List<String>> peers) {
        if (peers == null || peers.isEmpty()) return Map.of();
        Map<String, List<String>> copy = new LinkedHashMap<>();
        peers.forEach((channel, ids) -> copy.put(channel, ids == null ? List.of() : List.copyOf(ids)));
        return Map.copyOf(copy);
    }

    /**
     * What one tenant (or the single-tenant deployment) may send to.
     *
     * @param allowedChannels channel ids; empty = none
     * @param allowedPeers    per-channel recipient ids; a channel without an entry allows
     *                        any recipient on it
     */
    public record TenantScope(List<String> allowedChannels, Map<String, List<String>> allowedPeers) {
        public TenantScope {
            allowedChannels = allowedChannels == null ? List.of() : List.copyOf(allowedChannels);
            allowedPeers = copyPeers(allowedPeers);
        }

        /** Allows nothing. */
        public static TenantScope none() {
            return new TenantScope(null, null);
        }

        public boolean isChannelAllowed(String channelId) {
            return channelId != null && allowedChannels.contains(channelId);
        }

        public boolean isRecipientAllowed(String channelId, String peerId) {
            if (!isChannelAllowed(channelId) || peerId == null) return false;
            List<String> peers = allowedPeers.get(channelId);
            return peers == null || peers.isEmpty() || peers.contains(peerId);
        }
    }

    /**
     * Identity used by the standalone {@code --stdio} launcher. stdio has no transport
     * authentication, so the operator who starts the process names the principal it acts
     * as. A blank principal (the default) means every stdio tool call is refused.
     *
     * @param principal name the local process acts as; blank = refuse
     * @param tenantId  tenant to act for in multi-tenant mode
     * @param roles     authorities granted to the local principal
     */
    public record Stdio(String principal, String tenantId, List<String> roles) {
        public Stdio {
            roles = roles == null ? List.of() : List.copyOf(roles);
        }

        public static Stdio defaults() {
            return new Stdio(null, null, null);
        }

        public boolean configured() {
            return principal != null && !principal.isBlank();
        }
    }
}
