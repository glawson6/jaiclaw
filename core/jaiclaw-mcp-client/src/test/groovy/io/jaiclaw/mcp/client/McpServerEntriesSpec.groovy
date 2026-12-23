package io.jaiclaw.mcp.client

import io.jaiclaw.config.JaiClawProperties
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment
import spock.lang.Specification

class McpServerEntriesSpec extends Specification {

    static StandardEnvironment env(Map<String, Object> props) {
        def e = new StandardEnvironment()
        e.propertySources.addFirst(new MapPropertySource("test", props))
        e
    }

    static JaiClawProperties bindRoot(StandardEnvironment e) {
        Binder.get(e).bind("jaiclaw", Bindable.of(JaiClawProperties)).orElse(JaiClawProperties.builder().build())
    }

    def "flat jaiclaw.mcp-servers.<name> form binds, including the agent-bridge fields"() {
        given:
        def e = env([
                "jaiclaw.mcp-servers.calendar.type"           : "sse",
                "jaiclaw.mcp-servers.calendar.url"            : "http://localhost:8283/sse",
                "jaiclaw.mcp-servers.calendar.tool-prefix"    : "calendar_",
                "jaiclaw.mcp-servers.calendar.tools[0]"       : "create_event",
                "jaiclaw.mcp-servers.calendar.tools[1]"       : "complete_task",
                "jaiclaw.mcp-servers.calendar.profiles"       : "messaging,coding",
                "jaiclaw.mcp-servers.calendar.expose-to-agent": "true",
                "jaiclaw.mcp-servers.audit.type"              : "http",
                "jaiclaw.mcp-servers.audit.url"               : "http://localhost:8091/mcp/audit",
                "jaiclaw.mcp-servers.cron-manager.type"       : "http",
                "jaiclaw.mcp-servers.cron-manager.url"        : "http://localhost:8090/mcp/cron-manager",
                "jaiclaw.mcp-servers.cron-manager.enabled"    : "false",
                "jaiclaw.mcp-servers.cron-manager.expose-to-agent": "false",
        ])

        when:
        def servers = McpServerEntries.resolve(e, bindRoot(e))

        then:
        servers.keySet() == ["calendar", "audit", "cron-manager"] as Set
        with(servers.calendar) {
            type() == "sse"
            url() == "http://localhost:8283/sse"
            toolPrefix() == "calendar_"
            tools() == ["create_event", "complete_task"]
            profiles() == ["messaging", "coding"]
            enabled()
            exposeToAgent()
            args() == []
        }
        with(servers.audit) {
            enabled()
            !exposeToAgent()      // default: not exposed
        }
        with(servers."cron-manager") {
            !enabled()
            !exposeToAgent()
            toolPrefix() == ""
            tools() == []
        }
    }

    def "the flat form is ignored by JaiClawProperties alone — the reason this resolver exists"() {
        given:
        def e = env(["jaiclaw.mcp-servers.calendar.type": "sse", "jaiclaw.mcp-servers.calendar.url": "u"])

        expect:
        bindRoot(e).mcpServers().servers().isEmpty()
    }

    def "nested jaiclaw.mcp-servers.servers.<name> form still works and is not treated as a server"() {
        given:
        def e = env([
                "jaiclaw.mcp-servers.servers.calendar.type": "sse",
                "jaiclaw.mcp-servers.servers.calendar.url" : "u",
        ])

        when:
        def servers = McpServerEntries.resolve(e, bindRoot(e))

        then:
        servers.keySet() == ["calendar"] as Set
        servers.calendar.type() == "sse"
    }

    def "no configuration yields no servers"() {
        expect:
        McpServerEntries.resolve(env([:]), null).isEmpty()
        McpServerEntries.resolve(null, null).isEmpty()
    }
}
