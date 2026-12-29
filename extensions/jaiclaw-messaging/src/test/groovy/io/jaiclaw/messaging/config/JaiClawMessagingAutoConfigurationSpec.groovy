package io.jaiclaw.messaging.config

import io.jaiclaw.agent.session.SessionManager
import io.jaiclaw.channel.ChannelRegistry
import io.jaiclaw.gateway.GatewayService
import io.jaiclaw.messaging.mcp.MessagingMcpToolProvider
import io.jaiclaw.messaging.security.MessagingCallerResolver
import io.jaiclaw.messaging.security.SpringSecurityMessagingCallerResolver
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import spock.lang.Specification

import java.util.function.Supplier

class JaiClawMessagingAutoConfigurationSpec extends Specification {

    GatewayService gatewayService = Mock()
    SessionManager sessionManager = Mock()

    ApplicationContextRunner runner() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(JaiClawMessagingAutoConfiguration))
                .withBean(ChannelRegistry, { -> new ChannelRegistry() } as Supplier)
                .withBean(GatewayService, { -> gatewayService } as Supplier)
                .withBean(SessionManager, { -> sessionManager } as Supplier)
    }

    def "the messaging MCP server is not registered by default"() {
        expect:
        runner().run { ctx ->
            assert ctx.getBeanNamesForType(MessagingMcpToolProvider).length == 0
        }
    }

    def "enabled=false explicitly registers nothing"() {
        expect:
        runner().withPropertyValues("jaiclaw.messaging.enabled=false").run { ctx ->
            assert ctx.getBeanNamesForType(MessagingMcpToolProvider).length == 0
        }
    }

    def "enabled=true registers the provider with the Spring Security caller resolver"() {
        expect:
        runner().withPropertyValues("jaiclaw.messaging.enabled=true",
                "jaiclaw.messaging.allowed-channels[0]=telegram").run { ctx ->
            assert ctx.getBeanNamesForType(MessagingMcpToolProvider).length == 1
            assert ctx.getBean(MessagingCallerResolver) instanceof SpringSecurityMessagingCallerResolver
            MessagingMcpProperties p = ctx.getBean(MessagingMcpProperties)
            assert p.allowedChannels() == ["telegram"]
            assert p.maxRecipientsPerBroadcast() == 50
        }
    }

    def "with no security context every tool is refused"() {
        expect:
        runner().withPropertyValues("jaiclaw.messaging.enabled=true").run { ctx ->
            MessagingMcpToolProvider provider = ctx.getBean(MessagingMcpToolProvider)
            assert provider.execute("list_channels", [:], null).content() == "Not authenticated"
        }
    }
}
