package io.jaiclaw.mcp.client

import io.jaiclaw.core.mcp.McpToolDefinition
import io.jaiclaw.core.mcp.McpToolProvider
import io.jaiclaw.core.mcp.McpToolResult
import io.jaiclaw.core.tenant.TenantContext
import io.jaiclaw.core.tool.ToolContext
import io.jaiclaw.core.tool.ToolDefinition
import io.jaiclaw.core.tool.ToolProfile
import io.jaiclaw.core.tool.ToolResult
import spock.lang.Specification

class RemoteMcpToolCallbackSpec extends Specification {

    static final String SCHEMA = '{"type":"object","properties":{"title":{"type":"string"}},"required":["title"]}'
    def ctx = new ToolContext("agent", "agent:test:acct:peer", "s1", "/tmp")

    McpToolProvider provider = Mock() {
        getServerName() >> "calendar"
        getServerDescription() >> "Calendar server"
    }

    def "definition carries the remote name, description and input schema"() {
        when:
        def cb = new RemoteMcpToolCallback(provider, new McpToolDefinition("create_event", "Create an event", SCHEMA))
        ToolDefinition d = cb.definition()

        then:
        d.name() == "create_event"
        d.description() == "Create an event"
        d.inputSchema() == SCHEMA
        d.section() == RemoteMcpToolCallback.SECTION
        d.source() == ToolDefinition.SOURCE_MCP
        d.keywords().contains("calendar")
        d.profiles() == RemoteMcpToolCallback.DEFAULT_PROFILES
        d.isAvailableIn(ToolProfile.CODING)
        d.isAvailableIn(ToolProfile.MESSAGING)
        d.isAvailableIn(ToolProfile.FULL)
        !d.isAvailableIn(ToolProfile.MINIMAL)
        cb.serverName() == "calendar"
        cb.remoteToolName() == "create_event"
    }

    def "local name may carry a prefix but the call uses the remote name"() {
        given:
        def cb = new RemoteMcpToolCallback(provider, new McpToolDefinition("create_event", "d", SCHEMA),
                "calendar_create_event", Set.of(ToolProfile.MESSAGING))

        when:
        def result = cb.execute([title: "Dentist"], ctx)

        then:
        1 * provider.execute("create_event", [title: "Dentist"], _) >> McpToolResult.success('{"id":"e1"}')
        cb.definition().name() == "calendar_create_event"
        cb.definition().profiles() == Set.of(ToolProfile.MESSAGING)
        result instanceof ToolResult.Success
        (result as ToolResult.Success).content() == '{"id":"e1"}'
        (result as ToolResult.Success).metadata() == [mcpServer: "calendar", mcpTool: "create_event"]
    }

    def "remote isError becomes ToolResult.Error with the remote message"() {
        given:
        def cb = new RemoteMcpToolCallback(provider, new McpToolDefinition("delete_event", "d", SCHEMA))
        provider.execute("delete_event", _, _) >> McpToolResult.error("Event not found: e42")

        when:
        def result = cb.execute([id: "e42"], ctx)

        then:
        result instanceof ToolResult.Error
        (result as ToolResult.Error).message() == "Event not found: e42"
    }

    def "a provider exception becomes ToolResult.Error"() {
        given:
        def cb = new RemoteMcpToolCallback(provider, new McpToolDefinition("t", "d", SCHEMA))
        provider.execute(*_) >> { throw new IllegalStateException("SSE MCP server not connected: calendar") }

        when:
        def result = cb.execute([:], ctx)

        then:
        result instanceof ToolResult.Error
        (result as ToolResult.Error).message().contains("not connected")
        (result as ToolResult.Error).cause() instanceof IllegalStateException
    }

    def "null parameters are sent as an empty map and a null result is an error"() {
        given:
        def cb = new RemoteMcpToolCallback(provider, new McpToolDefinition("t", "d", SCHEMA))

        when:
        def result = cb.execute(null, ctx)

        then:
        1 * provider.execute("t", [:], _) >> null
        result instanceof ToolResult.Error
    }

    def "blank description and schema get safe defaults"() {
        when:
        def d = new RemoteMcpToolCallback(provider, new McpToolDefinition("ping", "", null)).definition()

        then:
        d.description().contains("ping")
        d.description().contains("calendar")
        d.inputSchema().contains('"type":"object"')
    }

    def "rejects a nameless remote tool"() {
        when:
        new RemoteMcpToolCallback(provider, new McpToolDefinition(" ", "d", SCHEMA))

        then:
        thrown(IllegalArgumentException)
    }
}
