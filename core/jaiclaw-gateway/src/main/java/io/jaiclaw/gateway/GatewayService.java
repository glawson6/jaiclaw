package io.jaiclaw.gateway;

import io.jaiclaw.agent.AgentRuntime;
import io.jaiclaw.agent.AgentRuntimeContext;
import io.jaiclaw.agent.ownership.MentionDetector;
import io.jaiclaw.agent.ownership.ThreadOwnershipTracker;
import io.jaiclaw.agent.session.SessionManager;
import io.jaiclaw.channel.*;
import io.jaiclaw.channel.chunking.MessageChunker;
import io.jaiclaw.config.TenantAgentConfig;
import io.jaiclaw.config.TenantAgentConfigService;
import io.jaiclaw.core.agent.AgentHookDispatcher;
import io.jaiclaw.core.hook.event.HookEvent;
import io.jaiclaw.core.hook.event.MessageReceivedEvent;
import io.jaiclaw.core.model.AgentIdentity;
import io.jaiclaw.core.ops.EmergencyStop;
import io.jaiclaw.core.model.AssistantMessage;
import io.jaiclaw.core.model.MediaAttachment;
import io.jaiclaw.core.tenant.TenantContext;
import io.jaiclaw.core.tenant.TenantContextHolder;
import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.core.tool.ToolProfile;
import io.jaiclaw.core.tool.ToolProfileHolder;
import io.jaiclaw.gateway.attachment.AttachmentRouter;
import io.jaiclaw.gateway.attachment.RouterResult;
import io.jaiclaw.gateway.channel.TenantChannelAdapterRegistry;
import io.jaiclaw.gateway.tenant.TenantResolver;
import io.jaiclaw.gateway.webhook.sender.VerifiedWebhookSenderProfiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.jaiclaw.core.model.Session;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Core gateway service that bridges channel adapters to the agent runtime.
 * Handles inbound message routing and outbound response delivery.
 * Sets {@link TenantContextHolder} before agent execution if a {@link TenantResolver} is configured.
 */
public class GatewayService implements ChannelMessageHandler {

    private static final Logger log = LoggerFactory.getLogger(GatewayService.class);

    private final AgentRuntime agentRuntime;
    private final SessionManager sessionManager;
    private final ChannelRegistry channelRegistry;
    private final String defaultAgentId;
    private final TenantResolver tenantResolver;
    private final AttachmentRouter attachmentRouter;
    private final TenantGuard tenantGuard;
    /**
     * Profile used when no authentication filter established one. Configured via
     * {@code jaiclaw.security.default-tool-profile}; defaults to {@code MINIMAL}
     * since 2.0.0 (it was the fail-open {@code FULL} through 1.4.x).
     */
    private ToolProfile defaultToolProfile = ToolProfile.MINIMAL;
    private final TenantAgentConfigService tenantAgentConfigService;
    private final TenantChannelAdapterRegistry tenantChannelAdapterRegistry;
    private final ThreadOwnershipTracker ownershipTracker;
    private AgentHookDispatcher hooks;
    private boolean autoVision = true;
    private EmergencyStop emergencyStop;
    private String estopMessage = GatewayProperties.DEFAULT_ESTOP_MESSAGE;
    private VerifiedWebhookSenderProfiles verifiedWebhookSenderProfiles = VerifiedWebhookSenderProfiles.disabled();

    public static Builder builder() { return new Builder(); }

    public GatewayService(AgentRuntime agentRuntime,
                          SessionManager sessionManager,
                          ChannelRegistry channelRegistry,
                          String defaultAgentId,
                          TenantResolver tenantResolver,
                          AttachmentRouter attachmentRouter,
                          TenantGuard tenantGuard,
                          TenantAgentConfigService tenantAgentConfigService,
                          TenantChannelAdapterRegistry tenantChannelAdapterRegistry,
                          ThreadOwnershipTracker ownershipTracker) {
        this.agentRuntime = agentRuntime;
        this.sessionManager = sessionManager;
        this.channelRegistry = channelRegistry;
        this.defaultAgentId = defaultAgentId;
        this.tenantResolver = tenantResolver;
        this.attachmentRouter = attachmentRouter;
        this.tenantGuard = tenantGuard;
        this.tenantAgentConfigService = tenantAgentConfigService;
        this.tenantChannelAdapterRegistry = tenantChannelAdapterRegistry;
        this.ownershipTracker = ownershipTracker;
    }

    /**
     * Wires the {@link AgentHookDispatcher} after construction so {@link MessageReceivedEvent}
     * can be fired on each inbound message. Optional — null dispatcher means no events fire.
     */
    /**
     * Sets the profile used when no authentication filter established one.
     *
     * <p>Defaults to {@link ToolProfile#MINIMAL} since 2.0.0 — fail-<em>closed</em>.
     * Through 1.4.x the default was {@link ToolProfile#FULL}; deployments that
     * relied on it must set {@code jaiclaw.security.default-tool-profile: FULL}
     * explicitly (or, better, give each API key / token a profile of its own).
     */
    public void setDefaultToolProfile(ToolProfile defaultToolProfile) {
        if (defaultToolProfile != null) {
            this.defaultToolProfile = defaultToolProfile;
        }
    }

    /**
     * Wires the opt-in elevation for verified, allow-listed webhook senders
     * ({@code jaiclaw.gateway.webhook.verified-sender-tool-profiles}). Null
     * restores the default: every webhook message keeps {@code WEBHOOK_SAFE}.
     */
    public void setVerifiedWebhookSenderProfiles(VerifiedWebhookSenderProfiles profiles) {
        this.verifiedWebhookSenderProfiles = profiles != null ? profiles : VerifiedWebhookSenderProfiles.disabled();
    }

    public void setHookDispatcher(AgentHookDispatcher hooks) {
        this.hooks = hooks;
    }

    /**
     * Toggle auto-vision (image + PDF attachment auto-injection as Spring AI
     * {@code Media} on the agent's user message). Default {@code true}.
     * Driven by {@code jaiclaw.gateway.auto-vision} when wired through the
     * Spring Boot starter.
     */
    public void setAutoVision(boolean autoVision) {
        this.autoVision = autoVision;
    }

    /**
     * Wires the global emergency stop. Optional — a null stop means the gateway
     * never refuses on ESTOP grounds, which is the behaviour of every release
     * before 1.2.0.
     *
     * @param emergencyStop the sentinel reader
     * @param estopMessage  refusal text sent to the user while engaged; falls back
     *                      to {@link GatewayProperties#DEFAULT_ESTOP_MESSAGE}
     */
    public void setEmergencyStop(EmergencyStop emergencyStop, String estopMessage) {
        this.emergencyStop = emergencyStop;
        if (estopMessage != null && !estopMessage.isBlank()) this.estopMessage = estopMessage;
    }

    /**
     * True when the operator has paused the gateway. One filesystem check; no
     * caching, so a pause takes effect on the very next inbound message.
     */
    private boolean estopEngaged() {
        return emergencyStop != null && emergencyStop.isEngaged();
    }

    /**
     * Handle an inbound message from any channel adapter.
     * Routes to the agent runtime and delivers the response back through the originating channel.
     */
    @Override
    public void onMessage(ChannelMessage message) {
        String sessionKey = message.sessionKey(defaultAgentId);
        log.info("Inbound message on {}: sessionKey={}", message.channelId(), sessionKey);

        // Emergency stop: refuse NEW work only. Turns already in flight are never
        // interrupted — see docs/user/EMERGENCY-STOP.md.
        if (estopEngaged()) {
            log.info("ESTOP engaged — refusing inbound message on {} (sessionKey={})",
                    message.channelId(), sessionKey);
            deliverErrorResponse(message, estopMessage);
            return;
        }

        fireMessageReceived(message, sessionKey, defaultAgentId);

        // Resolve tenant from channel metadata
        Optional<TenantContext> tenant = resolveTenantFromChannel(message);
        tenant.ifPresent(TenantContextHolder::set);

        // Fail-closed in MULTI mode: reject unresolved tenant
        if (tenantGuard != null && tenantGuard.isMultiTenant() && tenant.isEmpty()) {
            log.warn("MULTI mode: rejected message on {} — no tenant resolved", message.channelId());
            deliverErrorResponse(message, "No tenant context could be resolved for this request.");
            return;
        }

        // Attachment processing: route via SPI + auto-inject image/PDF as Media.
        // Result collected here and passed into agentRuntime.run() further below.
        List<MediaAttachment> mediaForAgent = new ArrayList<>();
        List<String> routerAnnotations = new ArrayList<>();
        try {
            if (message.hasAttachments()) {
                TenantContext tc = tenant.orElse(null);
                for (var attachment : message.attachments()) {
                    AttachmentPayload payload;
                    try {
                        payload = AttachmentPayload.of(
                                attachment.name(), attachment.mimeType(), attachment.data());
                    } catch (Exception e) {
                        log.warn("Failed to build payload for attachment {}: {}",
                                attachment.name(), e.getMessage());
                        continue;
                    }

                    // Auto-vision: forward image + PDF to the agent as Media
                    // when the operator hasn't disabled it.
                    if (autoVision && isImageOrPdf(payload.mimeType())) {
                        try {
                            mediaForAgent.add(new MediaAttachment(
                                    payload.mimeType(), payload.bytes(), payload.filename()));
                        } catch (IllegalArgumentException badPayload) {
                            log.warn("Skipping malformed media attachment {}: {}",
                                    payload.filename(), badPayload.getMessage());
                        }
                    }

                    // Router still runs for every attachment so apps can
                    // annotate (returning text to prepend) or claim handling.
                    if (attachmentRouter != null) {
                        try {
                            RouterResult result = attachmentRouter.route(payload, message, tc);
                            if (result != null) {
                                result.annotation().ifPresent(routerAnnotations::add);
                            }
                        } catch (Exception e) {
                            log.warn("AttachmentRouter failed for {}: {}",
                                    attachment.name(), e.getMessage());
                        }
                    }
                }
            }

            // Resolve per-tenant agent config if available
            String tenantId = tenant.map(TenantContext::getTenantId).orElse("default");
            TenantAgentConfig tenantConfig = null;
            if (tenantAgentConfigService != null) {
                tenantConfig = tenantAgentConfigService.resolve(tenantId);
            }

            boolean stateless = channelRegistry.isStateless(message.channelId());
            Session session;
            if (stateless) {
                String tid = tenant.map(TenantContext::getTenantId).orElse(null);
                session = Session.create(UUID.randomUUID().toString(), sessionKey, defaultAgentId, tid);
            } else {
                session = sessionManager.getOrCreate(sessionKey, defaultAgentId);
            }
            ToolProfile toolProfile = ToolProfileHolder.getOrDefault(defaultToolProfile);
            // The adapter has verified the request and accepted the sender by the
            // time it calls onMessage, so this is the earliest safe point to lift
            // the webhook path's WEBHOOK_SAFE clamp for a verified, allow-listed
            // sender. A no-op unless configured; never touches ToolProfileHolder —
            // the profile travels in the AgentRuntimeContext built below.
            toolProfile = verifiedWebhookSenderProfiles.resolve(message, toolProfile);

            // Build identity from tenant config or use default
            AgentIdentity identity = tenantConfig != null && tenantConfig.identity() != null
                    ? new AgentIdentity(
                        tenantConfig.agentId(),
                        tenantConfig.identity().name(),
                        tenantConfig.identity().description())
                    : AgentIdentity.DEFAULT;

            String agentId = tenantConfig != null ? tenantConfig.agentId() : defaultAgentId;

            // Thread ownership: check @mentions and existing ownership
            agentId = resolveAgentViaOwnership(message.content(), sessionKey, agentId);

            AgentRuntimeContext context = new AgentRuntimeContext(
                    agentId, sessionKey, session, identity, toolProfile, ".", tenantConfig, stateless);

            // Prepend any router-supplied annotation snippets to the user input.
            String body = message.content() == null ? "" : message.content();
            String agentInput = routerAnnotations.isEmpty()
                    ? body
                    : routerAnnotations.stream().reduce((a, b) -> a + "\n" + b).orElse("")
                            + (body.isEmpty() ? "" : "\n" + body);

            agentRuntime.run(agentInput, mediaForAgent, context)
                    .orTimeout(5, TimeUnit.MINUTES)
                    .thenAccept(response -> deliverResponse(message, response))
                    .exceptionally(ex -> {
                        log.error("Failed to process message for session {}", sessionKey, ex);
                        deliverErrorResponse(message, ex.getMessage());
                        return null;
                    });
        } finally {
            TenantContextHolder.clear();
        }
    }

    /**
     * Synchronous message handling — used by the REST API.
     * Caller must set TenantContextHolder before calling this method.
     */
    public AssistantMessage handleSync(String channelId, String accountId, String peerId, String content) {
        ChannelMessage inbound = ChannelMessage.inbound(
                UUID.randomUUID().toString(), channelId, accountId, peerId, content, null);
        String sessionKey = inbound.sessionKey(defaultAgentId);

        var session = sessionManager.getOrCreate(sessionKey, defaultAgentId);
        ToolProfile toolProfile = ToolProfileHolder.getOrDefault(defaultToolProfile);
        AgentRuntimeContext context = new AgentRuntimeContext(
                defaultAgentId, sessionKey, session,
                io.jaiclaw.core.model.AgentIdentity.DEFAULT, toolProfile, ".");

        return agentRuntime.run(content, context).join();
    }

    /**
     * Async message handling — returns future for WebSocket streaming.
     * Caller must set TenantContextHolder before calling this method.
     */
    public CompletableFuture<AssistantMessage> handleAsync(String sessionKey, String content) {
        if (estopEngaged()) {
            log.info("ESTOP engaged — refusing handleAsync for sessionKey={}", sessionKey);
            return CompletableFuture.completedFuture(AssistantMessage.builder()
                    .id(UUID.randomUUID().toString())
                    .content(estopMessage)
                    .build());
        }
        var session = sessionManager.getOrCreate(sessionKey, defaultAgentId);
        ToolProfile toolProfile = ToolProfileHolder.getOrDefault(defaultToolProfile);
        AgentRuntimeContext context = new AgentRuntimeContext(
                defaultAgentId, sessionKey, session,
                io.jaiclaw.core.model.AgentIdentity.DEFAULT, toolProfile, ".");
        return agentRuntime.run(content, context);
    }

    /**
     * Resolve tenant from request attributes (used by GatewayController for REST requests).
     */
    public Optional<TenantContext> resolveTenant(Map<String, String> attributes) {
        if (tenantResolver == null) return Optional.empty();
        return tenantResolver.resolve(attributes);
    }

    private Optional<TenantContext> resolveTenantFromChannel(ChannelMessage message) {
        if (tenantResolver == null) return Optional.empty();
        return tenantResolver.resolve(Map.of(
                "channelId", message.channelId(),
                "accountId", message.accountId() != null ? message.accountId() : ""
        ));
    }

    private void fireMessageReceived(ChannelMessage message, String sessionKey, String agentId) {
        if (hooks == null) return;
        try {
            hooks.fireVoid(MessageReceivedEvent.of(
                    agentId, sessionKey, message.channelId(),
                    message.accountId(), message.peerId(), message.content()));
        } catch (Exception e) {
            log.warn("MessageReceivedEvent hook failed: {}", e.getMessage());
        }
    }

    private void deliverResponse(ChannelMessage inbound, AssistantMessage response) {
        // Try tenant-specific adapter first, then fall back to global
        Optional<ChannelAdapter> adapter = Optional.empty();
        if (tenantChannelAdapterRegistry != null) {
            TenantContext tc = TenantContextHolder.get();
            if (tc != null) {
                adapter = tenantChannelAdapterRegistry.getAdapter(tc.getTenantId(), inbound.channelId());
            }
        }
        if (adapter.isEmpty()) {
            adapter = channelRegistry.get(inbound.channelId());
        }

        adapter.ifPresentOrElse(
                a -> {
                    List<String> chunks = MessageChunker.chunk(response.content(), a.platformLimits());
                    for (String chunk : chunks) {
                        ChannelMessage outbound = ChannelMessage.outbound(
                                UUID.randomUUID().toString(),
                                inbound.channelId(),
                                inbound.accountId(),
                                inbound.peerId(),
                                chunk);
                        DeliveryResult result = a.sendMessage(outbound);
                        if (result instanceof DeliveryResult.Failure f) {
                            log.warn("Failed to deliver chunk on {}: {} - {}",
                                    inbound.channelId(), f.errorCode(), f.message());
                            break;
                        }
                    }
                },
                () -> log.warn("No adapter found for channel: {}", inbound.channelId())
        );
    }

    /**
     * Resolve which agent should handle the message based on @mentions and thread ownership.
     * If an @mention is detected, force-assign ownership. Otherwise, check existing ownership.
     * Falls back to the provided defaultAgent if ownership tracking is disabled or no owner exists.
     */
    private String resolveAgentViaOwnership(String content, String threadKey, String defaultAgent) {
        if (ownershipTracker == null) {
            return defaultAgent;
        }

        // Check for @mention → force-assign to mentioned agent
        Optional<String> mention = MentionDetector.firstMention(content);
        if (mention.isPresent()) {
            String mentionedAgent = mention.get();
            ownershipTracker.forceAssign(threadKey, mentionedAgent);
            log.debug("@mention detected: agent {} now owns thread {}", mentionedAgent, threadKey);
            return mentionedAgent;
        }

        // Check existing thread ownership
        Optional<String> owner = ownershipTracker.getOwner(threadKey);
        if (owner.isPresent()) {
            // Refresh ownership TTL on continued conversation
            ownershipTracker.claim(threadKey, owner.get());
            return owner.get();
        }

        // No mention and no existing owner — claim for default agent
        ownershipTracker.claim(threadKey, defaultAgent);
        return defaultAgent;
    }

    private void deliverErrorResponse(ChannelMessage inbound, String errorMessage) {
        ChannelMessage outbound = ChannelMessage.outbound(
                UUID.randomUUID().toString(),
                inbound.channelId(),
                inbound.accountId(),
                inbound.peerId(),
                "I encountered an error processing your message. Please try again.");

        channelRegistry.get(inbound.channelId())
                .ifPresent(adapter -> adapter.sendMessage(outbound));
    }

    /**
     * Start all channel adapters.
     */
    public void start() {
        channelRegistry.startAll(this);
        log.info("Gateway started with {} channel adapters", channelRegistry.size());
    }

    /**
     * Stop all channel adapters.
     */
    public void stop() {
        channelRegistry.stopAll();
        log.info("Gateway stopped");
    }

    private static boolean isImageOrPdf(String mimeType) {
        if (mimeType == null || mimeType.isBlank()) return false;
        return mimeType.startsWith("image/")
                || "application/pdf".equalsIgnoreCase(mimeType);
    }

    public static final class Builder {
        private AgentRuntime agentRuntime;
        private SessionManager sessionManager;
        private ChannelRegistry channelRegistry;
        private String defaultAgentId;
        private TenantResolver tenantResolver;
        private AttachmentRouter attachmentRouter;
        private TenantGuard tenantGuard;
        private TenantAgentConfigService tenantAgentConfigService;
        private TenantChannelAdapterRegistry tenantChannelAdapterRegistry;
        private ThreadOwnershipTracker ownershipTracker;
        private boolean autoVision = true;
        private ToolProfile defaultToolProfile;
        private VerifiedWebhookSenderProfiles verifiedWebhookSenderProfiles;

        public Builder agentRuntime(AgentRuntime agentRuntime) { this.agentRuntime = agentRuntime; return this; }
        public Builder sessionManager(SessionManager sessionManager) { this.sessionManager = sessionManager; return this; }
        public Builder channelRegistry(ChannelRegistry channelRegistry) { this.channelRegistry = channelRegistry; return this; }
        public Builder defaultAgentId(String defaultAgentId) { this.defaultAgentId = defaultAgentId; return this; }
        public Builder tenantResolver(TenantResolver tenantResolver) { this.tenantResolver = tenantResolver; return this; }
        public Builder attachmentRouter(AttachmentRouter attachmentRouter) { this.attachmentRouter = attachmentRouter; return this; }
        public Builder tenantGuard(TenantGuard tenantGuard) { this.tenantGuard = tenantGuard; return this; }
        public Builder tenantAgentConfigService(TenantAgentConfigService tenantAgentConfigService) { this.tenantAgentConfigService = tenantAgentConfigService; return this; }
        public Builder tenantChannelAdapterRegistry(TenantChannelAdapterRegistry tenantChannelAdapterRegistry) { this.tenantChannelAdapterRegistry = tenantChannelAdapterRegistry; return this; }
        public Builder ownershipTracker(ThreadOwnershipTracker ownershipTracker) { this.ownershipTracker = ownershipTracker; return this; }
        public Builder autoVision(boolean autoVision) { this.autoVision = autoVision; return this; }
        public Builder defaultToolProfile(ToolProfile defaultToolProfile) { this.defaultToolProfile = defaultToolProfile; return this; }
        public Builder verifiedWebhookSenderProfiles(VerifiedWebhookSenderProfiles profiles) { this.verifiedWebhookSenderProfiles = profiles; return this; }

        public GatewayService build() {
            GatewayService svc = new GatewayService(agentRuntime, sessionManager, channelRegistry, defaultAgentId,
                    tenantResolver, attachmentRouter, tenantGuard, tenantAgentConfigService,
                    tenantChannelAdapterRegistry, ownershipTracker);
            svc.setAutoVision(autoVision);
            svc.setDefaultToolProfile(defaultToolProfile);
            svc.setVerifiedWebhookSenderProfiles(verifiedWebhookSenderProfiles);
            return svc;
        }
    }
}
