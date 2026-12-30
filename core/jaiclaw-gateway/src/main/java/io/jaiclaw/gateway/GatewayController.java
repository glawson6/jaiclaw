package io.jaiclaw.gateway;

import io.jaiclaw.core.tenant.TenantContextHolder;
import io.jaiclaw.core.tool.ToolProfile;
import io.jaiclaw.core.tool.ToolProfileHolder;
import io.jaiclaw.gateway.webhook.sender.InboundWebhook;
import io.jaiclaw.gateway.webhook.sender.InboundWebhookContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * REST controller for the gateway. Provides:
 * <ul>
 *   <li>POST /api/chat — synchronous message send/receive</li>
 *   <li>POST /webhook/{channelId} — inbound webhook from channel platforms</li>
 *   <li>GET /api/channels — list registered channels</li>
 *   <li>GET /api/health — gateway health check</li>
 * </ul>
 * <p>
 * Tenant context is resolved from request headers (JWT) and set on
 * {@link TenantContextHolder} before agent execution.
 */
@RestController
public class GatewayController {

    private static final Logger log = LoggerFactory.getLogger(GatewayController.class);

    private final GatewayService gatewayService;
    private final WebhookDispatcher webhookDispatcher;

    public GatewayController(GatewayService gatewayService, WebhookDispatcher webhookDispatcher) {
        this.gatewayService = gatewayService;
        this.webhookDispatcher = webhookDispatcher;
    }

    /**
     * Synchronous chat endpoint — send a message and receive the agent's response.
     */
    @PostMapping("/api/chat")
    public ResponseEntity<ChatResponse> chat(
            @RequestBody ChatRequest request,
            @RequestHeader Map<String, String> headers) {

        // Resolve and set tenant context from request headers
        // Never overwrite a tenant already established by authentication —
        // TenantContextHolder.set() replaces unconditionally, so an unguarded
        // call here would let a later, less-trusted resolver win.
        if (TenantContextHolder.get() == null) {
            gatewayService.resolveTenant(headers).ifPresent(TenantContextHolder::set);
        }

        try {
            var response = gatewayService.handleSync(
                    request.channelId() != null ? request.channelId() : "api",
                    request.accountId() != null ? request.accountId() : "default",
                    request.peerId() != null ? request.peerId() : "user",
                    request.content());

            return ResponseEntity.ok(new ChatResponse(response.id(), response.content(),
                    io.jaiclaw.agent.AgentRuntime.failureOf(response).orElse(null)));
        } finally {
            TenantContextHolder.clear();
        }
    }

    /**
     * Webhook receiver — channel platforms POST inbound events here.
     * Each channel adapter registers a webhook handler via WebhookDispatcher.
     */
    @PostMapping("/webhook/{channelId}")
    public ResponseEntity<String> webhook(
            @PathVariable String channelId,
            @RequestBody String body,
            @RequestHeader Map<String, String> headers) {
        log.debug("Webhook received for channel: {}", channelId);
        // /webhook/** is permitAll, so the payload is attacker-controlled and the
        // caller is unauthenticated. Clamp the session to WEBHOOK_SAFE for the
        // duration of the dispatch — without this the agent inherits the
        // deployment default, which in 1.2.0 is still FULL.
        //
        // The clamp is applied here, BEFORE the adapter runs. A verified,
        // allow-listed sender may be raised above it (opt-in,
        // jaiclaw.gateway.webhook.verified-sender-tool-profiles) — but only
        // later, in GatewayService.onMessage, after the adapter has verified the
        // request and accepted the sender. The InboundWebhookContext marker is
        // what tells GatewayService the message came through this path.
        ToolProfile previous = ToolProfileHolder.get();
        ToolProfileHolder.set(ToolProfile.narrowest(previous, ToolProfile.WEBHOOK_SAFE));
        try {
            InboundWebhook inbound = new InboundWebhook(channelId, headers, body, previous);
            return InboundWebhookContext.within(inbound,
                    () -> webhookDispatcher.dispatch(channelId, body, headers));
        } finally {
            if (previous == null) {
                ToolProfileHolder.clear();
            } else {
                ToolProfileHolder.set(previous);
            }
        }
    }

    @GetMapping("/api/channels")
    public ResponseEntity<Map<String, Object>> channels() {
        return ResponseEntity.ok(Map.of("channels", webhookDispatcher.registeredChannels()));
    }

    @GetMapping("/api/health")
    public ResponseEntity<Map<String, String>> health() {
        return ResponseEntity.ok(Map.of("status", "UP", "component", "jaiclaw-gateway"));
    }

    public record ChatRequest(
            String content,
            String channelId,
            String accountId,
            String peerId
    ) {

        public static Builder builder() { return new Builder(); }

        public static final class Builder {
            private String content;
            private String channelId;
            private String accountId;
            private String peerId;

            public Builder content(String content) { this.content = content; return this; }
            public Builder channelId(String channelId) { this.channelId = channelId; return this; }
            public Builder accountId(String accountId) { this.accountId = accountId; return this; }
            public Builder peerId(String peerId) { this.peerId = peerId; return this; }

            public ChatRequest build() {
                return new ChatRequest(content, channelId, accountId, peerId);
            }
        }
}

    /**
     * Reply to {@code POST /api/chat}.
     *
     * @param id      message id
     * @param content the agent's answer, or on failure the configured plain sentence
     *                (never an exception or provider message)
     * @param error   null when the run succeeded; {@code "provider"} or {@code "general"} when it
     *                failed — the way to tell a failure from an answer (the status stays 200)
     */
    public record ChatResponse(
            String id,
            String content,
            String error
    ) {
        /** A successful reply. */
        public ChatResponse(String id, String content) {
            this(id, content, null);
        }
    }
}
