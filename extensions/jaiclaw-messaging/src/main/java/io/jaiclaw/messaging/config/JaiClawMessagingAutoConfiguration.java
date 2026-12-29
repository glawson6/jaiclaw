package io.jaiclaw.messaging.config;

import tools.jackson.databind.ObjectMapper;
import io.jaiclaw.agent.session.SessionManager;
import io.jaiclaw.channel.ChannelRegistry;
import io.jaiclaw.core.tenant.AuthenticatedTenantSupplier;
import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.core.tenant.TenantProperties;
import io.jaiclaw.gateway.GatewayService;
import io.jaiclaw.messaging.mcp.MessagingMcpToolProvider;
import io.jaiclaw.messaging.security.MessagingCallerResolver;
import io.jaiclaw.messaging.security.MessagingCallerResolvers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/**
 * Registers the messaging MCP server. Off unless {@code jaiclaw.messaging.enabled=true}.
 *
 * <p>Every tool requires an authenticated principal ({@link MessagingCallerResolver});
 * the default resolver reads Spring Security's context and refuses all calls when
 * Spring Security is absent. See {@link MessagingMcpProperties} for the role gates and
 * channel allow-lists.
 */
@AutoConfiguration
@AutoConfigureAfter(name = {
        "io.jaiclaw.autoconfigure.JaiClawGatewayAutoConfiguration",
        "io.jaiclaw.autoconfigure.JaiClawTenantAutoConfiguration"})
@ConditionalOnProperty(name = "jaiclaw.messaging.enabled", havingValue = "true")
public class JaiClawMessagingAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(JaiClawMessagingAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    public MessagingMcpProperties messagingMcpProperties(Environment environment) {
        return Binder.get(environment)
                .bind("jaiclaw.messaging", MessagingMcpProperties.class)
                .orElseGet(MessagingMcpProperties::defaults);
    }

    @Bean
    @ConditionalOnMissingBean
    public MessagingCallerResolver messagingCallerResolver(
            ObjectProvider<AuthenticatedTenantSupplier> tenantSupplier) {
        return MessagingCallerResolvers.detect(tenantSupplier.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean({ChannelRegistry.class, GatewayService.class, SessionManager.class})
    public MessagingMcpToolProvider messagingMcpToolProvider(
            ChannelRegistry channelRegistry,
            GatewayService gatewayService,
            SessionManager sessionManager,
            MessagingMcpProperties properties,
            MessagingCallerResolver callerResolver,
            ObjectProvider<TenantGuard> tenantGuard) {
        ObjectMapper objectMapper = tools.jackson.databind.json.JsonMapper.builder().build();
        TenantGuard guard = tenantGuard.getIfAvailable(() -> new TenantGuard(TenantProperties.DEFAULT));
        warnOnEmptyAllowList(properties, guard);
        log.info("Registering Messaging MCP tool provider (send-role='{}', read-role='{}', chat-role='{}', agent tool profile ≤ {})",
                properties.sendRole(), properties.readRole(), properties.chatRole(), properties.agentChatToolProfile());
        return MessagingMcpToolProvider.builder()
                .channelRegistry(channelRegistry)
                .gatewayService(gatewayService)
                .sessionManager(sessionManager)
                .properties(properties)
                .objectMapper(objectMapper)
                .callerResolver(callerResolver)
                .tenantGuard(guard)
                .build();
    }

    private static void warnOnEmptyAllowList(MessagingMcpProperties properties, TenantGuard guard) {
        if (guard.isMultiTenant()) {
            if (properties.tenants().isEmpty()) {
                log.warn("Messaging MCP is enabled in multi-tenant mode but jaiclaw.messaging.tenants is empty — "
                        + "no tenant may send. Add jaiclaw.messaging.tenants.<tenantId>.allowed-channels.");
            }
        } else if (properties.allowedChannels().isEmpty()) {
            log.warn("Messaging MCP is enabled but jaiclaw.messaging.allowed-channels is empty — nothing can be sent. "
                    + "An empty list means no channel (since 1.5.0).");
        }
    }
}
