package io.jaiclaw.mcp.client

import io.jaiclaw.config.McpServerProperties.McpServerEntry
import io.jaiclaw.core.mcp.McpToolDefinition
import io.jaiclaw.core.mcp.McpToolProvider
import io.jaiclaw.core.mcp.McpToolResult
import io.jaiclaw.core.tenant.TenantContext
import io.jaiclaw.core.tool.ToolCallback
import io.jaiclaw.core.tool.ToolContext
import io.jaiclaw.core.tool.ToolDefinition
import io.jaiclaw.core.tool.ToolProfile
import io.jaiclaw.core.tool.ToolResult
import io.jaiclaw.tools.ToolRegistry
import spock.lang.Specification

class RemoteMcpToolRegistrarSpec extends Specification {

    ToolRegistry toolRegistry = new ToolRegistry()
    RemoteMcpToolRegistrar registrar = new RemoteMcpToolRegistrar(toolRegistry)

    static McpServerEntry entry(Map opts = [:]) {
        new McpServerEntry("Calendar", "sse", null, null, "http://localhost:8283/sse", null, true,
                opts.prefix as String, opts.tools as List<String>,
                (opts.containsKey("expose") ? opts.expose : true) as Boolean, opts.profiles as List<String>)
    }

    static McpToolProvider stubProvider(String server, List<String> toolNames) {
        new McpToolProvider() {
            String getServerName() { server }
            String getServerDescription() { server }
            List<McpToolDefinition> getTools() {
                toolNames.collect { new McpToolDefinition(it, "desc of " + it, '{"type":"object"}') }
            }
            McpToolResult execute(String toolName, Map<String, Object> args, TenantContext tenant) {
                McpToolResult.success("${server}:${toolName}")
            }
        }
    }

    def "registers every remote tool of an exposed server, under its own name"() {
        when:
        registrar.onConnected("calendar", entry(), stubProvider("calendar", ["create_event", "list_events"]))

        then:
        toolRegistry.toolNames() == ["create_event", "list_events"] as Set
        toolRegistry.resolve("create_event").get() instanceof RemoteMcpToolCallback
        registrar.registeredTools("calendar") == ["create_event", "list_events"] as Set
    }

    def "applies tool-prefix and the exact-name allow-list"() {
        when:
        registrar.onConnected("calendar", entry(prefix: "calendar_", tools: ["create_event", "complete_task", "nope"]),
                stubProvider("calendar", ["create_event", "list_events", "complete_task"]))

        then:
        toolRegistry.toolNames() == ["calendar_create_event", "calendar_complete_task"] as Set

        when: "the prefixed tool is called"
        def result = toolRegistry.resolve("calendar_complete_task").get()
                .execute([:], new ToolContext("a", "k", "s", "/tmp"))

        then: "the remote, un-prefixed name is used"
        (result as ToolResult.Success).content() == "calendar:complete_task"
    }

    def "a server that does not set expose-to-agent registers nothing"() {
        when:
        registrar.onConnected("calendar", entry(expose: null), stubProvider("calendar", ["create_event"]))

        then:
        toolRegistry.size() == 0
    }

    def "expose-to-agent=false registers nothing"() {
        when:
        registrar.onConnected("calendar", entry(expose: false), stubProvider("calendar", ["create_event"]))

        then:
        toolRegistry.size() == 0
    }

    def "never shadows an existing tool from another source"() {
        given:
        def builtin = Stub(ToolCallback) {
            definition() >> new ToolDefinition("list_events", "local", "calendar")
        }
        toolRegistry.register(builtin)

        when:
        registrar.onConnected("calendar", entry(), stubProvider("calendar", ["create_event", "list_events"]))

        then:
        toolRegistry.resolve("list_events").get().is(builtin)
        toolRegistry.resolve("create_event").get() instanceof RemoteMcpToolCallback
        registrar.registeredTools("calendar") == ["create_event"] as Set
    }

    def "a reconnect replaces the server's previous tools"() {
        given:
        registrar.onConnected("calendar", entry(), stubProvider("calendar", ["a", "b"]))

        when:
        registrar.onConnected("calendar", entry(), stubProvider("calendar", ["b", "c"]))

        then:
        toolRegistry.toolNames() == ["b", "c"] as Set
    }

    def "configured profiles override the default; unknown names are ignored"() {
        when:
        registrar.onConnected("calendar", entry(profiles: ["messaging", "bogus"]), stubProvider("calendar", ["x"]))

        then:
        toolRegistry.resolve("x").get().definition().profiles() == [ToolProfile.MESSAGING] as Set
        toolRegistry.resolveForProfile(ToolProfile.MESSAGING)*.definition()*.name() == ["x"]
        toolRegistry.resolveForProfile(ToolProfile.CODING).isEmpty()
    }

    def "two servers can expose the same remote tool name with different prefixes"() {
        when:
        registrar.onConnected("work", entry(prefix: "work_"), stubProvider("work", ["create_event"]))
        registrar.onConnected("home", entry(prefix: "home_"), stubProvider("home", ["create_event"]))

        then:
        toolRegistry.toolNames() == ["work_create_event", "home_create_event"] as Set
    }

    def "no ToolRegistry available is a no-op"() {
        given:
        def noRegistry = new RemoteMcpToolRegistrar({ null }, null)

        when:
        noRegistry.onConnected("calendar", entry(), stubProvider("calendar", ["x"]))

        then:
        noExceptionThrown()
        noRegistry.registeredTools("calendar").isEmpty()
    }
}
