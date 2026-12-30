package io.jaiclaw.autoconfigure;

import io.jaiclaw.agent.AgentRuntime;
import io.jaiclaw.agent.session.SessionManager;
import io.jaiclaw.channel.ChannelRegistry;
import io.jaiclaw.config.JaiClawProperties;
import io.jaiclaw.config.TenantAgentConfigService;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;

import java.util.List;
import java.util.Map;

/**
 * Gateway auto-configuration — runs after {@link JaiClawAgentAutoConfiguration}
 * so that {@code @ConditionalOnBean(AgentRuntime.class)
@org.springframework.context.annotation.Import(
        io.jaiclaw.gateway.mcp.auth.McpAuthMetadataAutoConfiguration.class)} evaluates <em>after</em>
 * the {@code AgentRuntime} bean has been defined.
 *
 * <p>{@code @AutoConfigureAfter(JaiClawAgentAutoConfiguration.class)} ensures
 * ordering. The pre-0.8.0 monolithic {@code JaiClawAutoConfiguration} was split
 * into seven domain-scoped auto-configs (Phase 3 P3.4); the agent auto-config
 * is last in that DAG, so depending on it is equivalent to the old "after the
 * whole framework" semantics.
 */
@AutoConfiguration
@AutoConfigureAfter(value = JaiClawAgentAutoConfiguration.class,
        name = "io.jaiclaw.mcp.client.JaiClawMcpClientAutoConfiguration")
@ConditionalOnClass(name = "io.jaiclaw.gateway.GatewayService")
@ConditionalOnBean(AgentRuntime.class)
@EnableConfigurationProperties({
        io.jaiclaw.gateway.GatewayProperties.class,
        io.jaiclaw.gateway.admin.EstopAuthzProperties.class,
        io.jaiclaw.gateway.webhook.sender.WebhookSenderProfileProperties.class})
public class JaiClawGatewayAutoConfiguration {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(JaiClawGatewayAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnClass(name = "io.jaiclaw.gateway.WebhookDispatcher")
    public io.jaiclaw.gateway.WebhookDispatcher webhookDispatcher() {
        return new io.jaiclaw.gateway.WebhookDispatcher();
    }

    @Bean
    @ConditionalOnMissingBean(io.jaiclaw.gateway.tenant.TenantResolver.class)
    public io.jaiclaw.gateway.tenant.CompositeTenantResolver compositeTenantResolver(
            List<io.jaiclaw.gateway.tenant.TenantResolver> resolvers) {
        return new io.jaiclaw.gateway.tenant.CompositeTenantResolver(resolvers);
    }

    /**
     * Resolves the tenant from the validated security principal.
     *
     * <p>Replaces the removed {@code JwtTenantResolver}, which parsed the tenant
     * claim out of an <strong>unverified</strong> JWT payload and so allowed a
     * forged claim to establish tenant context. Registered only when an
     * {@link io.jaiclaw.core.tenant.AuthenticatedTenantSupplier} is present —
     * i.e. when {@code jaiclaw-security} is on the classpath.
     */
    @Bean
    @ConditionalOnMissingBean(name = "securityContextTenantResolver")
    @ConditionalOnBean(io.jaiclaw.core.tenant.AuthenticatedTenantSupplier.class)
    public io.jaiclaw.gateway.tenant.SecurityContextTenantResolver securityContextTenantResolver(
            io.jaiclaw.core.tenant.AuthenticatedTenantSupplier supplier) {
        return new io.jaiclaw.gateway.tenant.SecurityContextTenantResolver(supplier);
    }

    @Bean
    @ConditionalOnMissingBean(name = "botTokenTenantResolver")
    public io.jaiclaw.gateway.tenant.BotTokenTenantResolver botTokenTenantResolver() {
        return new io.jaiclaw.gateway.tenant.BotTokenTenantResolver();
    }

    @Bean
    @ConditionalOnMissingBean(io.jaiclaw.gateway.attachment.AttachmentRouter.class)
    public io.jaiclaw.gateway.attachment.LoggingAttachmentRouter loggingAttachmentRouter() {
        return new io.jaiclaw.gateway.attachment.LoggingAttachmentRouter();
    }

    @Bean
    @ConditionalOnMissingBean
    public io.jaiclaw.gateway.channel.TenantChannelAdapterRegistry tenantChannelAdapterRegistry() {
        return new io.jaiclaw.gateway.channel.TenantChannelAdapterRegistry();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(io.jaiclaw.gateway.mcp.McpServerRegistry.class)
    public io.jaiclaw.gateway.mcp.TenantMcpServerRegistry tenantMcpServerRegistry(
            io.jaiclaw.gateway.mcp.McpServerRegistry globalRegistry) {
        return new io.jaiclaw.gateway.mcp.TenantMcpServerRegistry(globalRegistry);
    }

    /**
     * Opt-in tool profile for verified, allow-listed webhook senders
     * ({@code jaiclaw.gateway.webhook.verified-sender-tool-profiles}). Validates the
     * configuration here, so a channel that is unregistered, cannot verify its
     * senders, has verification off or has no allow-list fails startup. With
     * nothing configured it never elevates.
     */
    @Bean
    @ConditionalOnMissingBean
    public io.jaiclaw.gateway.webhook.sender.VerifiedWebhookSenderProfiles verifiedWebhookSenderProfiles(
            io.jaiclaw.gateway.webhook.sender.WebhookSenderProfileProperties properties,
            ChannelRegistry channelRegistry,
            ObjectProvider<io.jaiclaw.gateway.webhook.sender.WebhookSenderVerifier> verifiers) {
        return io.jaiclaw.gateway.webhook.sender.VerifiedWebhookSenderProfiles.create(
                properties, channelRegistry, verifiers.orderedStream().toList());
    }

    @Bean
    @ConditionalOnMissingBean
    public io.jaiclaw.gateway.GatewayService gatewayService(
            AgentRuntime agentRuntime,
            SessionManager sessionManager,
            ChannelRegistry channelRegistry,
            JaiClawProperties properties,
            io.jaiclaw.gateway.GatewayProperties gatewayProperties,
            io.jaiclaw.gateway.tenant.CompositeTenantResolver tenantResolver,
            io.jaiclaw.gateway.attachment.AttachmentRouter attachmentRouter,
            ObjectProvider<io.jaiclaw.core.tenant.TenantGuard> tenantGuardProvider,
            ObjectProvider<TenantAgentConfigService> configServiceProvider,
            ObjectProvider<io.jaiclaw.gateway.channel.TenantChannelAdapterRegistry> tenantChannelRegistryProvider,
            ObjectProvider<io.jaiclaw.agent.ownership.ThreadOwnershipTracker> ownershipTrackerProvider,
            ObjectProvider<io.jaiclaw.core.ops.EmergencyStop> emergencyStopProvider,
            ObjectProvider<io.jaiclaw.gateway.webhook.sender.VerifiedWebhookSenderProfiles> verifiedSenderProvider,
            org.springframework.core.env.Environment environment) {
        io.jaiclaw.gateway.GatewayService svc = new io.jaiclaw.gateway.GatewayService(
                agentRuntime, sessionManager, channelRegistry,
                properties.agent().defaultAgent(), tenantResolver, attachmentRouter,
                tenantGuardProvider.getIfAvailable(),
                configServiceProvider.getIfAvailable(),
                tenantChannelRegistryProvider.getIfAvailable(),
                ownershipTrackerProvider.getIfAvailable());
        svc.setAutoVision(gatewayProperties.autoVision());
        svc.setEmergencyStop(emergencyStopProvider.getIfAvailable(), gatewayProperties.estopMessage());
        svc.setVerifiedWebhookSenderProfiles(verifiedSenderProvider.getIfAvailable());
        // Read via Environment rather than JaiClawSecurityProperties so the gateway
        // auto-config keeps working when jaiclaw-security is absent. The default is
        // MINIMAL since 1.5.0 (FULL through 1.4.x) — keep it in step with
        // JaiClawSecurityProperties.DEFAULT_TOOL_PROFILE.
        String explicitProfile = environment.getProperty("jaiclaw.security.default-tool-profile");
        boolean explicitlySet = explicitProfile != null && !explicitProfile.isBlank();
        String configuredProfile = explicitlySet ? explicitProfile.trim() : "MINIMAL";
        try {
            io.jaiclaw.core.tool.ToolProfile resolved =
                    io.jaiclaw.core.tool.ToolProfile.valueOf(configuredProfile.toUpperCase());
            svc.setDefaultToolProfile(resolved);
            if (!explicitlySet) {
                log.info("jaiclaw.security.default-tool-profile is unset — applying MINIMAL to "
                        + "requests that carry no authenticated tool profile (api-key mode, "
                        + "mode=none, and every channel-originated message). Through 1.4.x this "
                        + "default was FULL; set the property explicitly to choose another profile.");
            } else if (resolved == io.jaiclaw.core.tool.ToolProfile.FULL) {
                log.warn("jaiclaw.security.default-tool-profile=FULL — requests that carry no "
                        + "authenticated tool profile (api-key mode, mode=none, and every "
                        + "channel-originated message) receive unrestricted tool access, including "
                        + "shell and file tools. Prefer MINIMAL and grant wider profiles per "
                        + "API key / token role.");
            }
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(
                    "Invalid jaiclaw.security.default-tool-profile='" + configuredProfile
                            + "'. Valid values: NONE, MINIMAL, WEBHOOK_SAFE, MESSAGING, CODING, FULL.", e);
        }
        return svc;
    }

    /**
     * OpenAI-compatible chat endpoint at {@code POST /v1/chat/completions}.
     *
     * <p>Registered only when {@code jaiclaw.gateway.openai-api-enabled=true}. It
     * presents as a model API, so an adopter must enable it deliberately and
     * front it with their own authentication — the controller performs none.
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "jaiclaw.gateway", name = "openai-api-enabled", havingValue = "true")
    public io.jaiclaw.gateway.openai.OpenAiCompatController openAiCompatController(
            io.jaiclaw.gateway.GatewayService gatewayService,
            io.jaiclaw.gateway.GatewayProperties gatewayProperties) {
        log.warn("OpenAI-compatible API ENABLED at POST /v1/chat/completions — "
                + "this surface performs no authentication of its own; front /v1/** with "
                + "your existing auth. Session strategy: {}", gatewayProperties.openaiApiSessionStrategy());
        return new io.jaiclaw.gateway.openai.OpenAiCompatController(gatewayService, gatewayProperties);
    }

    /**
     * The global emergency stop. Always created — it is inert while the sentinel
     * file is absent, which is the default state, so there is nothing to gate on.
     * Components that consult it (gateway, cron, kanban, pipeline) take it as an
     * optional dependency, so removing this bean simply disables the feature.
     *
     * @see io.jaiclaw.core.ops.EmergencyStop
     */
    @Bean
    @ConditionalOnMissingBean
    public io.jaiclaw.core.ops.EmergencyStop emergencyStop() {
        return new io.jaiclaw.core.ops.EmergencyStop();
    }

    /**
     * Actuator control for the emergency stop at {@code /actuator/jaiclaw-estop}.
     * Only registered when Spring Boot Actuator is on the classpath.
     *
     * <p><strong>This endpoint mutates global state.</strong> Front
     * {@code /actuator/**} with your admin authentication — see
     * {@code docs/user/EMERGENCY-STOP.md}.
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnClass(name = "org.springframework.boot.actuate.endpoint.annotation.Endpoint")
    @ConditionalOnProperty(name = "jaiclaw.gateway.admin.estop.endpoint-enabled",
            havingValue = "true")
    public io.jaiclaw.gateway.admin.EstopActuatorEndpoint estopActuatorEndpoint(
            io.jaiclaw.core.ops.EmergencyStop emergencyStop,
            ObjectProvider<io.jaiclaw.core.agent.AgentHookDispatcher> hooksProvider,
            io.jaiclaw.gateway.admin.EstopAuthzProperties authz,
            org.springframework.core.env.Environment environment) {

        // mode=none installs anyRequest().permitAll(), so an exposed estop
        // endpoint there is a fleet-wide kill switch with no authentication in
        // front of it. The role check below would still deny, but refusing to
        // start is clearer than serving an endpoint that can only 403.
        String securityMode = environment.getProperty("jaiclaw.security.mode", "api-key");
        if ("none".equalsIgnoreCase(securityMode) && !authz.hasRole()) {
            throw new IllegalStateException(
                    "jaiclaw.gateway.admin.estop.endpoint-enabled=true with "
                            + "jaiclaw.security.mode=none and no estop role configured. The "
                            + "filter chain is permitAll in that mode, so this would expose an "
                            + "unauthenticated fleet-wide pause. Set "
                            + "jaiclaw.gateway.admin.estop.role, or use bin/jaiclaw pause "
                            + "(no HTTP surface, works when the app is wedged).");
        }
        if (!authz.hasRole()) {
            log.warn("Estop actuator endpoint is enabled but "
                    + "jaiclaw.gateway.admin.estop.role is not set — the write operation will "
                    + "be DENIED. Set the role to allow operators through.");
        }
        return new io.jaiclaw.gateway.admin.EstopActuatorEndpoint(
                emergencyStop, hooksProvider.getIfAvailable(), authz);
    }

    /**
     * Thread ownership tracker — activated when {@code jaiclaw.agent.ownership.enabled=true}.
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "jaiclaw.agent.ownership.enabled", havingValue = "true", matchIfMissing = false)
    public io.jaiclaw.agent.ownership.ThreadOwnershipTracker threadOwnershipTracker() {
        return new io.jaiclaw.agent.ownership.ThreadOwnershipTracker();
    }

    /**
     * Creates the gateway lifecycle. When a {@code TelegramUserIdFilter} bean is present
     * (auto-configured from {@code jaiclaw.channels.telegram.allowed-users}), creates a
     * {@link io.jaiclaw.gateway.FilteredGatewayLifecycle} that inserts the filter between
     * channel adapters and the GatewayService. Otherwise, creates the default lifecycle.
     */
    @Bean
    @ConditionalOnMissingBean
    public io.jaiclaw.gateway.GatewayLifecycle gatewayLifecycle(
            io.jaiclaw.gateway.GatewayService gatewayService,
            ChannelRegistry channelRegistry,
            ObjectProvider<io.jaiclaw.gateway.GatewayMessageFilter> messageFilterProvider) {
        // orderedStream(), not getIfAvailable(): filters compose, and a second
        // filter bean previously broke bean resolution outright. Ordering is
        // Spring's @Order convention — authorization and rate limiting run ahead
        // of filters that consume messages (e.g. approval replies).
        List<io.jaiclaw.gateway.GatewayMessageFilter> filters =
                messageFilterProvider.orderedStream().toList();
        if (!filters.isEmpty()) {
            return new io.jaiclaw.gateway.FilteredGatewayLifecycle(
                    gatewayService, channelRegistry, filters);
        }
        return new io.jaiclaw.gateway.GatewayLifecycle(gatewayService);
    }

    @Bean
    @ConditionalOnMissingBean
    public io.jaiclaw.gateway.GatewayController gatewayController(
            io.jaiclaw.gateway.GatewayService gatewayService,
            io.jaiclaw.gateway.WebhookDispatcher webhookDispatcher) {
        return new io.jaiclaw.gateway.GatewayController(gatewayService, webhookDispatcher);
    }

    @Bean
    @ConditionalOnMissingBean
    public io.jaiclaw.gateway.WebSocketSessionHandler webSocketSessionHandler(
            io.jaiclaw.gateway.GatewayService gatewayService) {
        return new io.jaiclaw.gateway.WebSocketSessionHandler(gatewayService);
    }

    /**
     * Registers {@link io.jaiclaw.gateway.WebSocketSessionHandler} at the
     * configured path when {@code spring-boot-starter-websocket} is on the
     * classpath. Without this, the handler bean would be created but no route
     * would dispatch to it — the documented {@code /ws/session/{sessionKey}}
     * endpoint would silently 404.
     *
     * <p>Configurable via:
     * <ul>
     *   <li>{@code jaiclaw.gateway.websocket.path} — handler URL pattern
     *       (default {@code /ws/session/**}). Spring's path pattern syntax,
     *       so {@code **} captures the {@code {sessionKey}} segment.</li>
     *   <li>{@code jaiclaw.gateway.websocket.allowed-origin-patterns} — CSV
     *       of origin patterns (default {@code *}). For production set to
     *       the explicit deployment origin(s); the {@code *} default is for
     *       dev only.</li>
     * </ul>
     *
     * <p>Found in the 0.8.0 e2e pre-release validation; fix shipped in 0.8.0.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.web.socket.config.annotation.WebSocketConfigurer")
    @org.springframework.web.socket.config.annotation.EnableWebSocket
    public static class JaiClawWebSocketConfiguration
            implements org.springframework.web.socket.config.annotation.WebSocketConfigurer {

        private final io.jaiclaw.gateway.WebSocketSessionHandler handler;
        private final String path;
        private final String[] allowedOriginPatterns;

        public JaiClawWebSocketConfiguration(
                io.jaiclaw.gateway.WebSocketSessionHandler handler,
                @org.springframework.beans.factory.annotation.Value(
                        "${jaiclaw.gateway.websocket.path:/ws/session/**}") String path,
                @org.springframework.beans.factory.annotation.Value(
                        "${jaiclaw.gateway.websocket.allowed-origin-patterns:*}")
                        String[] allowedOriginPatterns) {
            this.handler = handler;
            this.path = path;
            this.allowedOriginPatterns = allowedOriginPatterns;
        }

        @Override
        public void registerWebSocketHandlers(
                org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry registry) {
            registry.addHandler(handler, path)
                    .setAllowedOriginPatterns(allowedOriginPatterns);
        }
    }

    // McpServerRegistry and McpServerConfigBootstrap moved to jaiclaw-mcp-client
    // (io.jaiclaw.mcp.client.JaiClawMcpClientAutoConfiguration), which jaiclaw-gateway
    // depends on and which is ordered before this auto-configuration, so the
    // @ConditionalOnBean(McpServerRegistry.class) beans below still match.

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(io.jaiclaw.gateway.mcp.McpServerRegistry.class)
    public io.jaiclaw.gateway.mcp.McpController mcpController(
            io.jaiclaw.gateway.mcp.McpServerRegistry registry,
            io.jaiclaw.gateway.tenant.CompositeTenantResolver tenantResolver) {
        return new io.jaiclaw.gateway.mcp.McpController(registry, tenantResolver);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean(io.jaiclaw.gateway.mcp.McpServerRegistry.class)
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
            name = "jaiclaw.mcp.sse-server.enabled", havingValue = "true", matchIfMissing = true)
    public io.jaiclaw.gateway.mcp.transport.server.McpSseServerController mcpSseServerController(
            io.jaiclaw.gateway.mcp.McpServerRegistry registry,
            io.jaiclaw.gateway.tenant.CompositeTenantResolver tenantResolver,
            tools.jackson.databind.ObjectMapper objectMapper) {
        return new io.jaiclaw.gateway.mcp.transport.server.McpSseServerController(registry, tenantResolver, objectMapper);
    }

    @Bean
    @ConditionalOnMissingBean
    public io.jaiclaw.gateway.observability.GatewayMetrics gatewayMetrics() {
        return new io.jaiclaw.gateway.observability.GatewayMetrics();
    }

    @Bean
    @ConditionalOnMissingBean
    public io.jaiclaw.gateway.observability.GatewayHealthIndicator gatewayHealthIndicator(
            ChannelRegistry channelRegistry,
            io.jaiclaw.gateway.observability.GatewayMetrics metrics) {
        return new io.jaiclaw.gateway.observability.GatewayHealthIndicator(channelRegistry, metrics);
    }

    /**
     * Webhook event routing — activated when {@code jaiclaw.webhooks.enabled=true}.
     * Registers a {@link io.jaiclaw.gateway.webhook.WebhookRouteRegistry} and
     * {@link io.jaiclaw.gateway.webhook.WebhookEventController} for dispatching
     * incoming webhook events to registered route handlers.
     */
    @Configuration
    @ConditionalOnProperty(name = "jaiclaw.webhooks.enabled", havingValue = "true", matchIfMissing = false)
    static class WebhookRoutingConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public io.jaiclaw.gateway.webhook.WebhookRouteRegistry webhookRouteRegistry() {
            return new io.jaiclaw.gateway.webhook.WebhookRouteRegistry();
        }

        @Bean
        @ConditionalOnMissingBean
        public io.jaiclaw.gateway.webhook.WebhookEventController webhookEventController(
                io.jaiclaw.gateway.webhook.WebhookRouteRegistry registry) {
            return new io.jaiclaw.gateway.webhook.WebhookEventController(registry);
        }
    }

    /**
     * Tool approval over chat — activated when
     * {@code jaiclaw.approval.chat.enabled=true}.
     *
     * <p>Opt-in deliberately. Registering a {@code ToolApprovalHandler} changes
     * how every {@code PROMPT_ALWAYS} tool behaves, and since 1.3.0 an approval
     * requirement with no handler fails closed — so acquiring a handler by
     * upgrading would silently change which tool calls run and which are
     * denied. An operator asks for this.
     *
     * <p>The approval <em>window</em> is not configured here: it lives with the
     * rest of the loop policy at
     * {@code jaiclaw.agent.agents.<name>.tool-loop.approval}, because timing is
     * per-agent and per-tool while the approver is a deployment-wide identity.
     * This configuration reads the default agent's policy so the handler can
     * state the correct deadline in the message it sends.
     */
    @Configuration
    @ConditionalOnProperty(name = "jaiclaw.approval.chat.enabled", havingValue = "true")
    @EnableConfigurationProperties(io.jaiclaw.gateway.approval.ChatApprovalProperties.class)
    static class ChatApprovalConfiguration {

        private static final org.slf4j.Logger approvalLog =
                org.slf4j.LoggerFactory.getLogger(ChatApprovalConfiguration.class);

        @Bean
        @ConditionalOnMissingBean
        public io.jaiclaw.core.agent.PendingApprovalRegistry pendingApprovalRegistry() {
            return new io.jaiclaw.core.agent.PendingApprovalRegistry();
        }

        @Bean
        @ConditionalOnMissingBean(io.jaiclaw.gateway.approval.ApproverResolver.class)
        public io.jaiclaw.gateway.approval.ApproverResolver approverResolver(
                io.jaiclaw.gateway.approval.ChatApprovalProperties props) {
            List<io.jaiclaw.gateway.approval.Approver> approvers = props.toApprovers();
            if (approvers.isEmpty()) {
                // Say it at startup rather than letting it surface as a denied
                // tool call hours later. The handler fails closed in this state.
                approvalLog.warn("jaiclaw.approval.chat.enabled=true but no usable approvers are "
                        + "configured — every tool call requiring approval will be DENIED. Set "
                        + "jaiclaw.approval.chat.approvers[0].{channel-id,peer-id}.");
            } else {
                approvalLog.info("Chat approval enabled — {} approver(s): {}",
                        approvers.size(),
                        approvers.stream()
                                .map(a -> a.channelId() + ":" + a.peerId())
                                .toList());
                approvers.stream()
                        .filter(a -> !a.restrictsUser())
                        .forEach(a -> approvalLog.warn("Approver {}:{} has no user-id — ANY "
                                + "participant of that conversation can approve tool calls. Ask in "
                                + "a direct message, or set jaiclaw.approval.chat.approvers[].user-id.",
                                a.channelId(), a.peerId()));
            }
            return new io.jaiclaw.gateway.approval.ConfiguredApproverResolver(approvers);
        }

        @Bean
        @ConditionalOnMissingBean(io.jaiclaw.core.agent.ToolApprovalHandler.class)
        public io.jaiclaw.core.agent.ToolApprovalHandler chatApprovalHandler(
                ChannelRegistry channelRegistry,
                io.jaiclaw.core.agent.PendingApprovalRegistry pending,
                io.jaiclaw.gateway.approval.ApproverResolver approverResolver,
                JaiClawProperties properties) {
            return new io.jaiclaw.gateway.approval.ChatApprovalHandler(
                    channelRegistry, pending, approverResolver,
                    resolveApprovalPolicy(properties));
        }

        /**
         * Consumes the approver's reply before it becomes an agent turn.
         *
         * <p>Ordered after {@code TelegramUserIdFilter} (100): there is no point
         * matching a reply from a peer whose traffic is about to be rejected.
         * Given the resolver so it can check the reply came from an approver
         * (and, with {@code user-id} set, from the approver's own account), and
         * the channel registry so it can tell the approver when a reply is
         * missing its code.
         */
        @Bean
        @Order(200)
        @ConditionalOnMissingBean(io.jaiclaw.gateway.approval.ApprovalReplyFilter.class)
        public io.jaiclaw.gateway.approval.ApprovalReplyFilter approvalReplyFilter(
                io.jaiclaw.core.agent.PendingApprovalRegistry pending,
                io.jaiclaw.gateway.approval.ApproverResolver approverResolver,
                ChannelRegistry channelRegistry) {
            return new io.jaiclaw.gateway.approval.ApprovalReplyFilter(
                    pending, approverResolver, channelRegistry);
        }

        /**
         * The default agent's approval policy, for the deadline quoted in the
         * question. Falls back to {@link io.jaiclaw.core.agent.ApprovalPolicy#DEFAULT}
         * when the agent config is absent.
         */
        private static io.jaiclaw.core.agent.ApprovalPolicy resolveApprovalPolicy(
                JaiClawProperties properties) {
            if (properties == null || properties.agent() == null) {
                return io.jaiclaw.core.agent.ApprovalPolicy.DEFAULT;
            }
            Map<String, io.jaiclaw.config.AgentProperties.AgentConfig> agents =
                    properties.agent().agents();
            io.jaiclaw.config.AgentProperties.AgentConfig agentConfig = agents != null
                    ? agents.getOrDefault(properties.agent().defaultAgent(),
                            io.jaiclaw.config.AgentProperties.AgentConfig.DEFAULT)
                    : io.jaiclaw.config.AgentProperties.AgentConfig.DEFAULT;
            return agentConfig.toolLoop().toConfig().approvalPolicy();
        }
    }

    /**
     * Admin HTTP RPC — activated when {@code jaiclaw.admin.enabled=true}.
     * Provides REST endpoints for session management, channel control,
     * tool listing, and runtime metrics.
     */
    @Configuration
    @ConditionalOnProperty(name = "jaiclaw.admin.enabled", havingValue = "true", matchIfMissing = false)
    @EnableConfigurationProperties(io.jaiclaw.gateway.admin.AdminAuthzProperties.class)
    static class AdminConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public io.jaiclaw.gateway.admin.AdminController adminController(
                SessionManager sessionManager,
                ChannelRegistry channelRegistry,
                io.jaiclaw.tools.ToolRegistry toolRegistry) {
            return new io.jaiclaw.gateway.admin.AdminController(
                    sessionManager, channelRegistry, toolRegistry);
        }

        /**
         * Bean referenced by {@code @PreAuthorize("@adminAuthzExpressions.admin()")}
         * on {@link io.jaiclaw.gateway.admin.AdminController}. The bean name
         * must match the SpEL expression exactly.
         */
        @Bean("adminAuthzExpressions")
        @ConditionalOnMissingBean
        public io.jaiclaw.gateway.admin.AdminAuthzExpressions adminAuthzExpressions(
                io.jaiclaw.gateway.admin.AdminAuthzProperties properties) {
            return new io.jaiclaw.gateway.admin.AdminAuthzExpressions(properties.roles());
        }

        /**
         * Startup WARN when the admin role gate cannot be enforced (method
         * security inactive → admin endpoints open) or can never pass
         * ({@code jaiclaw.security.mode=none} → every caller anonymous → 403).
         * SEV-005.
         */
        @Bean
        public io.jaiclaw.config.security.MethodSecurityGateCheck adminMethodSecurityGateCheck(
                org.springframework.beans.factory.ListableBeanFactory beanFactory) {
            return new io.jaiclaw.config.security.MethodSecurityGateCheck(
                    io.jaiclaw.gateway.admin.AdminController.class, List.of(
                            "GET /admin/sessions[/{key}]",
                            "DELETE /admin/sessions/{key}",
                            "GET /admin/channels",
                            "POST /admin/channels/{channelId}/restart",
                            "GET /admin/tools",
                            "GET /admin/metrics"), beanFactory);
        }
    }
}
