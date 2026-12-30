package io.jaiclaw.mcp.client;

import io.jaiclaw.config.JaiClawProperties;
import io.jaiclaw.core.mcp.McpResourceProvider;
import io.jaiclaw.core.mcp.McpToolProvider;
import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.core.tool.ToolProfile;
import io.jaiclaw.gateway.mcp.McpServerConfigBootstrap;
import io.jaiclaw.gateway.mcp.McpServerRegistry;
import io.jaiclaw.gateway.mcp.transport.McpTransportFactory;
import io.jaiclaw.tools.ToolRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * MCP client auto-configuration (moved out of {@code JaiClawGatewayAutoConfiguration}
 * in 2.0.0 — the gateway no longer defines these beans).
 *
 * <ul>
 *   <li>{@link McpServerRegistry} — always (unless the app defines one), so gateway MCP
 *       hosting works exactly as before;</li>
 *   <li>{@link McpServerConfigBootstrap} — connects {@code jaiclaw.mcp-servers.*};
 *       off with {@code jaiclaw.mcp-client.enabled=false};</li>
 *   <li>{@link RemoteMcpToolRegistrar} — bridges remote tools into the agent's
 *       {@code ToolRegistry} when {@code jaiclaw-tools} is on the classpath.</li>
 * </ul>
 *
 * <p>Ordered before the gateway auto-configuration so the gateway's
 * {@code @ConditionalOnBean(McpServerRegistry.class)} beans (MCP controller,
 * SSE server, tenant registry) still see the registry.
 */
@AutoConfiguration(beforeName = "io.jaiclaw.autoconfigure.JaiClawGatewayAutoConfiguration")
@EnableConfigurationProperties(McpClientProperties.class)
public class JaiClawMcpClientAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(JaiClawMcpClientAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    public McpServerRegistry mcpServerRegistry(
            ObjectProvider<List<McpToolProvider>> toolProviders,
            ObjectProvider<List<McpResourceProvider>> resourceProviders) {
        return new McpServerRegistry(
                toolProviders.getIfAvailable(List::of),
                resourceProviders.getIfAvailable(List::of));
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "jaiclaw.mcp-client", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public McpServerConfigBootstrap mcpServerConfigBootstrap(
            Environment environment,
            ObjectProvider<JaiClawProperties> properties,
            McpServerRegistry registry,
            ObjectProvider<McpServerConnectionListener> listeners,
            McpClientProperties clientProperties) {
        return new McpServerConfigBootstrap(
                McpServerEntries.resolve(environment, properties.getIfAvailable()),
                registry,
                listeners.orderedStream().toList(),
                clientProperties.reconnect().toPolicy(),
                McpTransportFactory::create);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.jaiclaw.tools.ToolRegistry")
    @ConditionalOnProperty(prefix = "jaiclaw.mcp-client", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    static class AgentToolBridgeConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public RemoteMcpToolRegistrar remoteMcpToolRegistrar(
                ObjectProvider<ToolRegistry> toolRegistry,
                ObjectProvider<TenantGuard> tenantGuard,
                McpClientProperties clientProperties) {
            // TenantGuard is resolved lazily (it is defined by a later auto-configuration);
            // absent = single-tenant.
            return new RemoteMcpToolRegistrar(toolRegistry::getIfAvailable,
                    parseProfiles(clientProperties.defaultToolProfiles()),
                    tenantGuard::getIfAvailable);
        }
    }

    static Set<ToolProfile> parseProfiles(List<String> names) {
        Set<ToolProfile> out = EnumSet.noneOf(ToolProfile.class);
        if (names != null) {
            for (String n : names) {
                if (n == null || n.isBlank()) continue;
                try {
                    out.add(ToolProfile.valueOf(n.trim().toUpperCase(Locale.ROOT).replace('-', '_')));
                } catch (IllegalArgumentException e) {
                    log.warn("jaiclaw.mcp-client.default-tool-profiles: ignoring unknown profile '{}'", n);
                }
            }
        }
        return out.isEmpty() ? RemoteMcpToolCallback.DEFAULT_PROFILES : out;
    }
}
