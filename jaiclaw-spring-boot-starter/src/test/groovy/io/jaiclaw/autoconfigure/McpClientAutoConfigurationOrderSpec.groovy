package io.jaiclaw.autoconfigure

import io.jaiclaw.mcp.client.JaiClawMcpClientAutoConfiguration
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.context.annotation.Configurations
import spock.lang.Specification

/**
 * McpServerRegistry / McpServerConfigBootstrap moved from the gateway auto-config to
 * jaiclaw-mcp-client in 1.5.0. The gateway's @ConditionalOnBean(McpServerRegistry)
 * beans (McpController, McpSseServerController, TenantMcpServerRegistry) only match
 * if the MCP client auto-config is processed first.
 */
class McpClientAutoConfigurationOrderSpec extends Specification {

    def "MCP client auto-config is ordered before the gateway auto-config"() {
        when:
        def sorted = Configurations.getClasses(
                AutoConfigurations.of(JaiClawGatewayAutoConfiguration, JaiClawAgentAutoConfiguration,
                        JaiClawMcpClientAutoConfiguration, JaiClawToolsAutoConfiguration))

        then:
        sorted.indexOf(JaiClawMcpClientAutoConfiguration) < sorted.indexOf(JaiClawGatewayAutoConfiguration)
        sorted.indexOf(JaiClawAgentAutoConfiguration) < sorted.indexOf(JaiClawGatewayAutoConfiguration)
    }

    def "the gateway auto-config no longer defines the MCP client beans"() {
        expect:
        !JaiClawGatewayAutoConfiguration.declaredMethods*.name.any {
            it in ["mcpServerRegistry", "mcpServerConfigBootstrap"]
        }
    }
}
