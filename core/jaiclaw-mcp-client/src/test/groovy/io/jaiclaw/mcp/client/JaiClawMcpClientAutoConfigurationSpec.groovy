package io.jaiclaw.mcp.client

import io.jaiclaw.gateway.mcp.McpServerConfigBootstrap
import io.jaiclaw.gateway.mcp.McpServerRegistry
import io.jaiclaw.tools.ToolRegistry
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

class JaiClawMcpClientAutoConfigurationSpec extends Specification {

    def runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JaiClawMcpClientAutoConfiguration))

    @Shared @AutoCleanup
    InProcessSseMcpServer server = new InProcessSseMcpServer().start()

    def "defines registry, bootstrap and agent bridge by default"() {
        expect:
        runner.run { ctx ->
            assert ctx.getBeansOfType(McpServerRegistry).size() == 1
            assert ctx.getBeansOfType(McpServerConfigBootstrap).size() == 1
            assert ctx.getBeansOfType(RemoteMcpToolRegistrar).size() == 1
            assert ctx.getBean(McpClientProperties).reconnect().enabled()
        }
    }

    def "jaiclaw.mcp-client.enabled=false keeps only the registry (gateway hosting unaffected)"() {
        expect:
        runner.withPropertyValues("jaiclaw.mcp-client.enabled=false").run { ctx ->
            assert ctx.getBeansOfType(McpServerRegistry).size() == 1
            assert ctx.getBeansOfType(McpServerConfigBootstrap).isEmpty()
            assert ctx.getBeansOfType(RemoteMcpToolRegistrar).isEmpty()
        }
    }

    def "backs off when the application defines its own registry"() {
        given:
        def mine = new McpServerRegistry()

        expect:
        runner.withBean(McpServerRegistry, { mine }).run { ctx ->
            assert ctx.getBeansOfType(McpServerRegistry).size() == 1
            assert ctx.getBean(McpServerRegistry).is(mine)
        }
    }

    def "flat jaiclaw.mcp-servers config connects at startup and bridges tools into the ToolRegistry"() {
        expect:
        runner.withBean(ToolRegistry, { new ToolRegistry() })
                .withPropertyValues(
                        "jaiclaw.mcp-servers.calendar.type=sse",
                        "jaiclaw.mcp-servers.calendar.url=${server.sseUrl}",
                        "jaiclaw.mcp-servers.calendar.tool-prefix=calendar_",
                        "jaiclaw.mcp-servers.calendar.expose-to-agent=true",
                        "jaiclaw.mcp-servers.calendar.tools=echo,add")
                .run { ctx ->
                    assert ctx.startupFailure == null
                    def tools = ctx.getBean(ToolRegistry)
                    assert ctx.getBean(McpServerRegistry).hasToolProvider("calendar")
                    assert tools.toolNames() == ["calendar_echo", "calendar_add"] as Set
                }
    }

    def "an unreachable server does not fail startup"() {
        given:
        def port = new ServerSocket(0).withCloseable { it.localPort }

        expect:
        runner.withBean(ToolRegistry, { new ToolRegistry() })
                .withPropertyValues(
                        "jaiclaw.mcp-servers.down.type=sse",
                        "jaiclaw.mcp-servers.down.url=http://127.0.0.1:${port}/sse",
                        "jaiclaw.mcp-client.reconnect.initial-delay=10s")
                .run { ctx ->
                    assert ctx.startupFailure == null
                    assert !ctx.getBean(McpServerRegistry).hasToolProvider("down")
                }
    }
}
