package io.jaiclaw.messaging.mcp;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import io.jaiclaw.agent.session.SessionManager;
import io.jaiclaw.channel.*;
import io.jaiclaw.core.mcp.McpToolDefinition;
import io.jaiclaw.core.mcp.McpToolProvider;
import io.jaiclaw.core.mcp.McpToolResult;
import io.jaiclaw.core.model.AssistantMessage;
import io.jaiclaw.core.model.Message;
import io.jaiclaw.core.model.Session;
import io.jaiclaw.core.tenant.TenantContext;
import io.jaiclaw.core.tenant.TenantContextHolder;
import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.core.tenant.TenantProperties;
import io.jaiclaw.core.tool.ToolProfile;
import io.jaiclaw.core.tool.ToolProfileHolder;
import io.jaiclaw.gateway.GatewayService;
import io.jaiclaw.messaging.config.MessagingMcpProperties;
import io.jaiclaw.messaging.config.MessagingMcpProperties.TenantScope;
import io.jaiclaw.messaging.security.MessagingAccessPolicy;
import io.jaiclaw.messaging.security.MessagingCaller;
import io.jaiclaw.messaging.security.MessagingCallerResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * MCP tool provider exposing messaging channel tools.
 * Server name: {@code messaging}, with 8 tools for channel messaging and agent-routed chat.
 *
 * <p>Every call is authorised before it runs (SEV-008):
 * <ul>
 *   <li>No authenticated, non-anonymous caller → refused.</li>
 *   <li>{@code send_message}, {@code broadcast_message}, {@code agent_chat_async} and
 *       {@code agent_chat} with delivery need the send role and may only reach channels
 *       (and recipients) allowed for the caller's tenant. A broadcast is checked as a
 *       whole before anything is sent (SEV-005b).</li>
 *   <li>{@code list_sessions} / {@code get_conversation} show only the caller's tenant,
 *       and only the caller's own {@code agent_chat} sessions unless it holds the read
 *       role.</li>
 *   <li>{@code agent_chat} sessions are keyed by the authenticated principal, never by a
 *       caller-chosen peer id, and the agent runs under at most
 *       {@code agent-chat-tool-profile}.</li>
 *   <li>Errors returned to the caller are generic; causes are logged.</li>
 * </ul>
 */
public class MessagingMcpToolProvider implements McpToolProvider {

    private static final Logger log = LoggerFactory.getLogger(MessagingMcpToolProvider.class);
    private static final String SERVER_NAME = "messaging";
    private static final String SERVER_DESCRIPTION = "Channel messaging — send/receive messages, manage sessions, agent-routed chat across Telegram, Slack, Discord, SMS, Email, and more";

    /** Channel ids that may appear in a session key — keeps the key structure unforgeable. */
    private static final Pattern CHANNEL_ID = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");
    private static final String DEFAULT_CHAT_CHANNEL = "mcp";
    private static final String ASYNC_AGENT_ID = "default";

    static final String NOT_AUTHENTICATED = "Not authenticated";
    static final String FORBIDDEN = "Forbidden: caller lacks the required role";
    static final String CROSS_TENANT = "cross-tenant access denied";
    static final String CHANNEL_NOT_ALLOWED = "Channel not allowed";
    static final String RECIPIENT_NOT_ALLOWED = "Recipient not allowed";
    static final String SESSION_NOT_FOUND = "Session not found";
    static final String GENERIC_FAILURE = "Tool execution failed";
    static final String TENANT_REQUIRED = "Tenant required";

    private final ChannelRegistry channelRegistry;
    private final GatewayService gatewayService;
    private final SessionManager sessionManager;
    private final MessagingMcpProperties properties;
    private final ObjectMapper objectMapper;
    private final MessagingCallerResolver callerResolver;
    private final TenantGuard tenantGuard;
    private final MessagingAccessPolicy policy;
    private final AtomicBoolean unauthenticatedWarned = new AtomicBoolean();

    private MessagingMcpToolProvider(Builder builder) {
        this.channelRegistry = Objects.requireNonNull(builder.channelRegistry, "channelRegistry");
        this.gatewayService = Objects.requireNonNull(builder.gatewayService, "gatewayService");
        this.sessionManager = Objects.requireNonNull(builder.sessionManager, "sessionManager");
        this.properties = builder.properties != null ? builder.properties : MessagingMcpProperties.defaults();
        this.objectMapper = builder.objectMapper != null ? builder.objectMapper
                : tools.jackson.databind.json.JsonMapper.builder().build();
        this.callerResolver = builder.callerResolver != null ? builder.callerResolver : MessagingCallerResolver.none();
        this.tenantGuard = builder.tenantGuard != null ? builder.tenantGuard : new TenantGuard(TenantProperties.DEFAULT);
        this.policy = new MessagingAccessPolicy(this.properties, this.tenantGuard);
    }

    public static Builder builder() {
        return new Builder();
    }

    /** A copy of this provider that resolves callers with {@code resolver} — used by the stdio launcher. */
    public MessagingMcpToolProvider withCallerResolver(MessagingCallerResolver resolver) {
        return builder()
                .channelRegistry(channelRegistry)
                .gatewayService(gatewayService)
                .sessionManager(sessionManager)
                .properties(properties)
                .objectMapper(objectMapper)
                .tenantGuard(tenantGuard)
                .callerResolver(resolver)
                .build();
    }

    @Override
    public String getServerName() { return SERVER_NAME; }

    @Override
    public String getServerDescription() { return SERVER_DESCRIPTION; }

    @Override
    public List<McpToolDefinition> getTools() {
        return List.of(
                new McpToolDefinition("list_channels", "List the messaging channels this caller may use, with running status", LIST_CHANNELS_SCHEMA),
                new McpToolDefinition("send_message", "Send a message through an allowed channel adapter", SEND_MESSAGE_SCHEMA),
                new McpToolDefinition("get_channel_status", "Get the status of an allowed channel adapter", GET_CHANNEL_STATUS_SCHEMA),
                new McpToolDefinition("list_sessions", "List conversation sessions visible to this caller", LIST_SESSIONS_SCHEMA),
                new McpToolDefinition("get_conversation", "Get message history for a session visible to this caller", GET_CONVERSATION_SCHEMA),
                new McpToolDefinition("broadcast_message", "Send a message to multiple allowed recipients across channels", BROADCAST_MESSAGE_SCHEMA),
                new McpToolDefinition("agent_chat", "Route a message through the agent runtime and return the response synchronously", AGENT_CHAT_SCHEMA),
                new McpToolDefinition("agent_chat_async", "Route a message through the agent runtime and deliver the response to an allowed channel asynchronously", AGENT_CHAT_ASYNC_SCHEMA)
        );
    }

    @Override
    public McpToolResult execute(String toolName, Map<String, Object> args, TenantContext tenant) {
        return TenantContextHolder.withTenant(tenant, () -> {
            try {
                if (!KNOWN_TOOLS.contains(toolName)) {
                    return McpToolResult.error("Unknown tool: " + toolName);
                }
                Optional<MessagingCaller> resolved = callerResolver.currentCaller();
                if (resolved.isEmpty()) {
                    warnUnauthenticatedOnce(toolName);
                    return McpToolResult.error(NOT_AUTHENTICATED);
                }
                MessagingCaller caller = resolved.get();
                String tenantId;
                try {
                    tenantId = policy.effectiveTenantId();
                } catch (IllegalStateException e) {
                    log.warn("Messaging MCP refused '{}' for principal '{}': multi-tenant mode and no tenant context",
                            toolName, caller.principal());
                    return McpToolResult.error(TENANT_REQUIRED);
                }
                if (caller.tenantId() != null && tenantId != null && !caller.tenantId().equals(tenantId)) {
                    log.warn("Messaging MCP: principal '{}' bound to tenant '{}' called {} for tenant '{}' — refused",
                            caller.principal(), caller.tenantId(), toolName, tenantId);
                    return McpToolResult.error(CROSS_TENANT);
                }
                Map<String, Object> safeArgs = args != null ? args : Map.of();
                return switch (toolName) {
                    case "list_channels" -> handleListChannels(tenantId);
                    case "send_message" -> handleSendMessage(safeArgs, caller, tenantId);
                    case "get_channel_status" -> handleGetChannelStatus(safeArgs, tenantId);
                    case "list_sessions" -> handleListSessions(safeArgs, caller, tenantId);
                    case "get_conversation" -> handleGetConversation(safeArgs, caller, tenantId);
                    case "broadcast_message" -> handleBroadcastMessage(safeArgs, caller, tenantId);
                    case "agent_chat" -> handleAgentChat(safeArgs, caller, tenantId);
                    case "agent_chat_async" -> handleAgentChatAsync(safeArgs, caller, tenantId);
                    default -> McpToolResult.error("Unknown tool: " + toolName);
                };
            } catch (MissingParameterException e) {
                return McpToolResult.error("Missing required parameter: " + e.parameter());
            } catch (Exception e) {
                log.error("Messaging MCP tool execution failed: {}", toolName, e);
                return McpToolResult.error(GENERIC_FAILURE);
            }
        });
    }

    private static final Set<String> KNOWN_TOOLS = Set.of(
            "list_channels", "send_message", "get_channel_status", "list_sessions",
            "get_conversation", "broadcast_message", "agent_chat", "agent_chat_async");

    private void warnUnauthenticatedOnce(String toolName) {
        if (unauthenticatedWarned.compareAndSet(false, true)) {
            log.warn("Messaging MCP refused '{}': no authenticated principal. Every messaging tool "
                    + "requires one — add jaiclaw-security (api-key, jwt or oidc mode) in front of /mcp, "
                    + "or set jaiclaw.messaging.stdio.principal for the --stdio launcher. "
                    + "Further refusals are logged at DEBUG.", toolName);
        } else {
            log.debug("Messaging MCP refused '{}': no authenticated principal", toolName);
        }
    }

    private McpToolResult forbidden(MessagingCaller caller, String toolName, String role) {
        log.info("Messaging MCP: principal '{}' lacks role '{}' for {}", caller.principal(), role, toolName);
        return McpToolResult.error(FORBIDDEN);
    }

    // ── Raw channel tools ──

    private McpToolResult handleListChannels(String tenantId) throws JacksonException {
        TenantScope scope = policy.scopeFor(tenantId);
        List<Map<String, Object>> channels = channelRegistry.all().stream()
                .filter(adapter -> scope.isChannelAllowed(adapter.channelId()))
                .map(adapter -> Map.<String, Object>of(
                        "channelId", adapter.channelId(),
                        "displayName", adapter.displayName(),
                        "running", adapter.isRunning(),
                        "supportsStreaming", adapter.supportsStreaming()
                ))
                .toList();
        return McpToolResult.success(toJson(Map.of("channels", channels, "count", channels.size())));
    }

    private McpToolResult handleSendMessage(Map<String, Object> args, MessagingCaller caller, String tenantId)
            throws JacksonException {
        if (!policy.canSend(caller)) {
            return forbidden(caller, "send_message", properties.sendRole());
        }
        String channelId = requireString(args, "channelId");
        String peerId = requireString(args, "peerId");
        String content = requireString(args, "content");

        TenantScope scope = policy.scopeFor(tenantId);
        if (!scope.isChannelAllowed(channelId)) {
            return McpToolResult.error(CHANNEL_NOT_ALLOWED);
        }
        if (!scope.isRecipientAllowed(channelId, peerId)) {
            return McpToolResult.error(RECIPIENT_NOT_ALLOWED);
        }

        Optional<ChannelAdapter> adapter = channelRegistry.get(channelId);
        if (adapter.isEmpty()) {
            return McpToolResult.error("Unknown channel: " + channelId);
        }

        ChannelMessage outbound = ChannelMessage.outbound(
                UUID.randomUUID().toString(), channelId, null, peerId, content);

        DeliveryResult result = adapter.get().sendMessage(outbound);
        return switch (result) {
            case DeliveryResult.Success s -> McpToolResult.success(toJson(Map.of(
                    "success", true,
                    "channelId", channelId,
                    "peerId", peerId,
                    "platformMessageId", s.platformMessageId())));
            case DeliveryResult.Failure f -> deliveryFailed(channelId, f);
        };
    }

    private McpToolResult deliveryFailed(String channelId, DeliveryResult.Failure failure) {
        log.warn("Messaging MCP delivery on '{}' failed: [{}] {}", channelId, failure.errorCode(), failure.message());
        return McpToolResult.error("Delivery failed: [" + failure.errorCode() + "]");
    }

    private McpToolResult handleGetChannelStatus(Map<String, Object> args, String tenantId) throws JacksonException {
        String channelId = requireString(args, "channelId");
        if (!policy.scopeFor(tenantId).isChannelAllowed(channelId)) {
            return McpToolResult.error(CHANNEL_NOT_ALLOWED);
        }

        Optional<ChannelAdapter> adapter = channelRegistry.get(channelId);
        if (adapter.isEmpty()) {
            return McpToolResult.error("Unknown channel: " + channelId);
        }

        ChannelAdapter a = adapter.get();
        return McpToolResult.success(toJson(Map.of(
                "channelId", a.channelId(),
                "displayName", a.displayName(),
                "running", a.isRunning(),
                "supportsStreaming", a.supportsStreaming()
        )));
    }

    private McpToolResult handleListSessions(Map<String, Object> args, MessagingCaller caller, String tenantId)
            throws JacksonException {
        boolean activeOnly = Boolean.parseBoolean(stringOrDefault(args, "activeOnly", "false"));
        int limit = intOrDefault(args, "limit", 50);

        List<Session> sessions = activeOnly
                ? sessionManager.listActiveSessions()
                : sessionManager.listSessions();

        List<Map<String, Object>> result = sessions.stream()
                .filter(s -> policy.canRead(caller, s, tenantId))
                .limit(Math.max(0, limit))
                .map(s -> Map.<String, Object>of(
                        "sessionKey", s.sessionKey(),
                        "agentId", s.agentId(),
                        "state", s.state().name(),
                        "messageCount", s.messages().size(),
                        "createdAt", s.createdAt().toString(),
                        "lastActiveAt", s.lastActiveAt().toString()
                ))
                .toList();

        return McpToolResult.success(toJson(Map.of("sessions", result, "count", result.size())));
    }

    private McpToolResult handleGetConversation(Map<String, Object> args, MessagingCaller caller, String tenantId)
            throws JacksonException {
        String sessionKey = requireString(args, "sessionKey");
        int limit = intOrDefault(args, "limit", 100);

        Optional<Session> session = sessionManager.get(sessionKey);
        // Same answer for "absent" and "not yours", so session keys cannot be probed.
        if (session.isEmpty() || !policy.canRead(caller, session.get(), tenantId)) {
            if (session.isPresent()) {
                log.info("Messaging MCP: principal '{}' denied read of a session it does not own", caller.principal());
            }
            return McpToolResult.error(SESSION_NOT_FOUND);
        }

        List<Message> messages = session.get().messages();
        List<Map<String, Object>> result = messages.stream()
                .skip(Math.max(0, messages.size() - Math.max(0, limit)))
                .map(m -> Map.<String, Object>of(
                        "role", m.getClass().getSimpleName().replace("Message", "").toLowerCase(),
                        "content", m.content(),
                        "timestamp", m.timestamp().toString()
                ))
                .toList();

        return McpToolResult.success(toJson(Map.of(
                "sessionKey", sessionKey,
                "messages", result,
                "count", result.size(),
                "totalMessages", messages.size()
        )));
    }

    private McpToolResult handleBroadcastMessage(Map<String, Object> args, MessagingCaller caller, String tenantId)
            throws JacksonException {
        if (!policy.canSend(caller)) {
            return forbidden(caller, "broadcast_message", properties.sendRole());
        }
        Object rawRecipients = args.get("recipients");
        if (!(rawRecipients instanceof List<?> recipients) || recipients.isEmpty()) {
            throw new MissingParameterException("recipients");
        }
        String content = requireString(args, "content");

        if (recipients.size() > properties.maxRecipientsPerBroadcast()) {
            return McpToolResult.error("Too many recipients: " + recipients.size()
                    + " exceeds maximum of " + properties.maxRecipientsPerBroadcast());
        }

        // SEV-005b: validate every recipient against the caller's tenant scope before
        // sending anything, so a broadcast is never half-delivered across a tenant boundary.
        TenantScope scope = policy.scopeFor(tenantId);
        List<String[]> targets = new ArrayList<>();
        List<Integer> rejected = new ArrayList<>();
        for (int i = 0; i < recipients.size(); i++) {
            String channelId = recipients.get(i) instanceof Map<?, ?> m ? asString(m.get("channelId")) : null;
            String peerId = recipients.get(i) instanceof Map<?, ?> m ? asString(m.get("peerId")) : null;
            if (channelId == null || peerId == null || !scope.isRecipientAllowed(channelId, peerId)) {
                rejected.add(i);
            } else {
                targets.add(new String[]{channelId, peerId});
            }
        }
        if (!rejected.isEmpty()) {
            log.warn("Messaging MCP: principal '{}' (tenant {}) broadcast refused — recipients {} outside its scope",
                    caller.principal(), tenantId, rejected);
            String reason = policy.isMultiTenant() ? CROSS_TENANT : RECIPIENT_NOT_ALLOWED;
            return McpToolResult.error(reason + ": recipients at index " + rejected + " are not allowed; nothing was sent");
        }

        int successCount = 0;
        int failureCount = 0;
        List<Map<String, Object>> failures = new ArrayList<>();

        for (String[] target : targets) {
            String channelId = target[0];
            String peerId = target[1];
            Optional<ChannelAdapter> adapter = channelRegistry.get(channelId);
            if (adapter.isEmpty()) {
                failureCount++;
                failures.add(Map.of("channelId", channelId, "peerId", peerId, "error", "Unknown channel"));
                continue;
            }

            ChannelMessage outbound = ChannelMessage.outbound(
                    UUID.randomUUID().toString(), channelId, null, peerId, content);
            DeliveryResult result = adapter.get().sendMessage(outbound);

            if (result instanceof DeliveryResult.Success) {
                successCount++;
            } else if (result instanceof DeliveryResult.Failure f) {
                failureCount++;
                log.warn("Messaging MCP broadcast delivery on '{}' failed: [{}] {}", channelId, f.errorCode(), f.message());
                failures.add(Map.of("channelId", channelId, "peerId", peerId,
                        "error", "Delivery failed: [" + f.errorCode() + "]"));
            }
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("totalRecipients", recipients.size());
        response.put("successCount", successCount);
        response.put("failureCount", failureCount);
        if (!failures.isEmpty()) {
            response.put("failures", failures);
        }
        return McpToolResult.success(toJson(response));
    }

    // ── Agent-routed tools ──

    private McpToolResult handleAgentChat(Map<String, Object> args, MessagingCaller caller, String tenantId)
            throws JacksonException {
        if (!policy.canChat(caller)) {
            return forbidden(caller, "agent_chat", properties.chatRole());
        }
        String content = requireString(args, "content");
        String channelId = stringOrDefault(args, "channelId", DEFAULT_CHAT_CHANNEL);
        boolean deliverToChannel = Boolean.parseBoolean(stringOrDefault(args, "deliverToChannel", "false"));
        if (!CHANNEL_ID.matcher(channelId).matches()) {
            return McpToolResult.error("Invalid channelId");
        }

        String deliveryPeer = null;
        if (deliverToChannel) {
            if (!policy.canSend(caller)) {
                return forbidden(caller, "agent_chat (delivery)", properties.sendRole());
            }
            deliveryPeer = requireString(args, "peerId");
            TenantScope scope = policy.scopeFor(tenantId);
            if (!scope.isChannelAllowed(channelId)) {
                return McpToolResult.error(CHANNEL_NOT_ALLOWED);
            }
            if (!scope.isRecipientAllowed(channelId, deliveryPeer)) {
                return McpToolResult.error(RECIPIENT_NOT_ALLOWED);
            }
        }

        // The session belongs to the authenticated principal, not to a caller-chosen peer.
        String sessionPeer = MessagingAccessPolicy.mcpPeerId(caller.principal());
        AssistantMessage response = withCappedToolProfile(() ->
                gatewayService.handleSync(channelId, MessagingAccessPolicy.MCP_ACCOUNT_ID, sessionPeer, content));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("response", response.content());
        body.put("modelId", response.modelId() != null ? response.modelId() : "");
        body.put("timestamp", response.timestamp().toString());

        if (deliverToChannel) {
            Optional<ChannelAdapter> adapter = channelRegistry.get(channelId);
            if (adapter.isEmpty()) {
                body.put("delivered", false);
            } else {
                ChannelMessage outbound = ChannelMessage.outbound(
                        UUID.randomUUID().toString(), channelId, null, deliveryPeer, response.content());
                DeliveryResult result = adapter.get().sendMessage(outbound);
                if (result instanceof DeliveryResult.Failure f) {
                    log.warn("Messaging MCP agent_chat delivery on '{}' failed: [{}] {}",
                            channelId, f.errorCode(), f.message());
                }
                body.put("delivered", result instanceof DeliveryResult.Success);
            }
        }
        return McpToolResult.success(toJson(body));
    }

    private McpToolResult handleAgentChatAsync(Map<String, Object> args, MessagingCaller caller, String tenantId)
            throws JacksonException {
        if (!policy.canSend(caller)) {
            return forbidden(caller, "agent_chat_async", properties.sendRole());
        }
        if (!policy.canChat(caller)) {
            return forbidden(caller, "agent_chat_async", properties.chatRole());
        }
        String content = requireString(args, "content");
        String channelId = requireString(args, "channelId");
        String peerId = requireString(args, "peerId");

        TenantScope scope = policy.scopeFor(tenantId);
        if (!scope.isChannelAllowed(channelId) || !CHANNEL_ID.matcher(channelId).matches()) {
            return McpToolResult.error(CHANNEL_NOT_ALLOWED);
        }
        if (!scope.isRecipientAllowed(channelId, peerId)) {
            return McpToolResult.error(RECIPIENT_NOT_ALLOWED);
        }

        String sessionKey = ASYNC_AGENT_ID + ":" + channelId + ":" + MessagingAccessPolicy.MCP_ACCOUNT_ID
                + ":" + MessagingAccessPolicy.mcpPeerId(caller.principal());

        // The continuation runs on whichever thread completes the future; carry the tenant there.
        TenantContext capturedTenant = TenantContextHolder.get();
        CompletableFuture<AssistantMessage> future =
                withCappedToolProfile(() -> gatewayService.handleAsync(sessionKey, content));
        future.thenAccept(response -> TenantContextHolder.withTenant(capturedTenant, () ->
                channelRegistry.get(channelId).ifPresent(adapter -> {
                    ChannelMessage outbound = ChannelMessage.outbound(
                            UUID.randomUUID().toString(), channelId, null, peerId, response.content());
                    DeliveryResult result = adapter.sendMessage(outbound);
                    if (result instanceof DeliveryResult.Failure f) {
                        log.warn("Messaging MCP async delivery on '{}' failed: [{}] {}",
                                channelId, f.errorCode(), f.message());
                    }
                })
        )).exceptionally(ex -> {
            log.error("Async agent chat failed for session {}", sessionKey, ex);
            return null;
        });

        return McpToolResult.success(toJson(Map.of(
                "accepted", true,
                "sessionKey", sessionKey,
                "channelId", channelId,
                "peerId", peerId
        )));
    }

    /** Runs {@code action} with the tool profile narrowed to {@code agent-chat-tool-profile}. */
    private <T> T withCappedToolProfile(Supplier<T> action) {
        ToolProfile previous = ToolProfileHolder.get();
        ToolProfile cap = properties.agentChatToolProfile();
        ToolProfileHolder.set(previous == null ? cap : ToolProfile.narrowest(previous, cap));
        try {
            return action.get();
        } finally {
            if (previous == null) {
                ToolProfileHolder.clear();
            } else {
                ToolProfileHolder.set(previous);
            }
        }
    }

    // ── Helpers ──

    /** A required argument is absent. Carries only the parameter name, never other text. */
    static final class MissingParameterException extends RuntimeException {
        private final String parameter;

        MissingParameterException(String parameter) {
            super(parameter, null, false, false);
            this.parameter = parameter;
        }

        String parameter() {
            return parameter;
        }
    }

    private String requireString(Map<String, Object> args, String key) {
        Object value = args.get(key);
        if (value == null || value.toString().isBlank()) {
            throw new MissingParameterException(key);
        }
        return value.toString();
    }

    private static String asString(Object value) {
        return value == null || value.toString().isBlank() ? null : value.toString();
    }

    private String stringOrDefault(Map<String, Object> args, String key, String defaultValue) {
        Object value = args.get(key);
        return (value != null && !value.toString().isBlank()) ? value.toString() : defaultValue;
    }

    private int intOrDefault(Map<String, Object> args, String key, int defaultValue) {
        Object value = args.get(key);
        if (value instanceof Number n) return n.intValue();
        if (value instanceof String s) {
            try { return Integer.parseInt(s); } catch (NumberFormatException e) { return defaultValue; }
        }
        return defaultValue;
    }

    private String toJson(Object value) throws JacksonException {
        return objectMapper.writeValueAsString(value);
    }

    /** Builder for {@link MessagingMcpToolProvider}. */
    public static final class Builder {
        private ChannelRegistry channelRegistry;
        private GatewayService gatewayService;
        private SessionManager sessionManager;
        private MessagingMcpProperties properties;
        private ObjectMapper objectMapper;
        private MessagingCallerResolver callerResolver;
        private TenantGuard tenantGuard;

        private Builder() {
        }

        public Builder channelRegistry(ChannelRegistry channelRegistry) { this.channelRegistry = channelRegistry; return this; }
        public Builder gatewayService(GatewayService gatewayService) { this.gatewayService = gatewayService; return this; }
        public Builder sessionManager(SessionManager sessionManager) { this.sessionManager = sessionManager; return this; }
        public Builder properties(MessagingMcpProperties properties) { this.properties = properties; return this; }
        public Builder objectMapper(ObjectMapper objectMapper) { this.objectMapper = objectMapper; return this; }
        /** Who is calling; defaults to {@link MessagingCallerResolver#none()} (refuse everything). */
        public Builder callerResolver(MessagingCallerResolver callerResolver) { this.callerResolver = callerResolver; return this; }
        /** Tenant mode; defaults to single-tenant. */
        public Builder tenantGuard(TenantGuard tenantGuard) { this.tenantGuard = tenantGuard; return this; }

        public MessagingMcpToolProvider build() {
            return new MessagingMcpToolProvider(this);
        }
    }

    // ── JSON Schema constants ──

    private static final String LIST_CHANNELS_SCHEMA = """
            {"type":"object","properties":{}}""";

    private static final String SEND_MESSAGE_SCHEMA = """
            {"type":"object","properties":{"channelId":{"type":"string","description":"Channel adapter ID (e.g. telegram, slack, sms)"},\
            "peerId":{"type":"string","description":"Recipient identifier on the channel"},\
            "content":{"type":"string","description":"Message text to send"}},"required":["channelId","peerId","content"]}""";

    private static final String GET_CHANNEL_STATUS_SCHEMA = """
            {"type":"object","properties":{"channelId":{"type":"string","description":"Channel adapter ID"}},"required":["channelId"]}""";

    private static final String LIST_SESSIONS_SCHEMA = """
            {"type":"object","properties":{"activeOnly":{"type":"boolean","description":"Only return active sessions"},\
            "limit":{"type":"integer","description":"Max sessions to return (default 50)"}}}""";

    private static final String GET_CONVERSATION_SCHEMA = """
            {"type":"object","properties":{"sessionKey":{"type":"string","description":"Session key to retrieve"},\
            "limit":{"type":"integer","description":"Max messages to return (most recent, default 100)"}},"required":["sessionKey"]}""";

    private static final String BROADCAST_MESSAGE_SCHEMA = """
            {"type":"object","properties":{"recipients":{"type":"array","items":{"type":"object","properties":\
            {"channelId":{"type":"string"},"peerId":{"type":"string"}},"required":["channelId","peerId"]},\
            "description":"List of recipients with channelId and peerId"},\
            "content":{"type":"string","description":"Message text to broadcast"}},"required":["recipients","content"]}""";

    private static final String AGENT_CHAT_SCHEMA = """
            {"type":"object","properties":{"content":{"type":"string","description":"Message to send to the agent"},\
            "channelId":{"type":"string","description":"Channel context (default: mcp)"},\
            "peerId":{"type":"string","description":"Recipient for deliverToChannel; the session itself is always keyed by the authenticated caller"},\
            "deliverToChannel":{"type":"boolean","description":"Also deliver the response through the channel adapter"}},"required":["content"]}""";

    private static final String AGENT_CHAT_ASYNC_SCHEMA = """
            {"type":"object","properties":{"content":{"type":"string","description":"Message to send to the agent"},\
            "channelId":{"type":"string","description":"Channel to deliver agent response to"},\
            "peerId":{"type":"string","description":"Recipient on the channel"}},"required":["content","channelId","peerId"]}""";
}
