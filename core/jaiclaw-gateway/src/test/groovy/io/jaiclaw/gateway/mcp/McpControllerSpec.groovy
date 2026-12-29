package io.jaiclaw.gateway.mcp

import io.jaiclaw.core.mcp.McpResourceContent
import io.jaiclaw.core.mcp.McpResourceDefinition
import io.jaiclaw.core.mcp.McpResourceProvider
import io.jaiclaw.core.mcp.McpToolDefinition
import io.jaiclaw.core.mcp.McpToolProvider
import io.jaiclaw.core.mcp.McpToolResult
import io.jaiclaw.core.tenant.TenantContext
import spock.lang.Specification

/** SEV-055: /mcp/{server} relays only to hosted providers and gateway-exposed client connections. */
class McpControllerSpec extends Specification {

    McpServerRegistry registry = new McpServerRegistry()
    McpController controller = new McpController(registry)

    static McpToolProvider provider(String name, List<String> calls = []) {
        new McpToolProvider() {
            String getServerName() { name }
            String getServerDescription() { name + " server" }
            List<McpToolDefinition> getTools() { [new McpToolDefinition("echo", "Echo", '{"type":"object"}')] }
            McpToolResult execute(String tool, Map<String, Object> args, TenantContext t) {
                calls << tool
                McpToolResult.success("${name}:${tool}")
            }
        }
    }

    static McpResourceProvider resources(String name) {
        new McpResourceProvider() {
            String getServerName() { name }
            String getServerDescription() { name }
            List<McpResourceDefinition> getResources() { [new McpResourceDefinition("doc://a", "A", "text/plain", null)] }
            Optional<McpResourceContent> read(String uri, TenantContext t) {
                Optional.of(new McpResourceContent(uri, "text/plain", "body"))
            }
        }
    }

    def "a locally hosted provider is served as before"() {
        given:
        def calls = []
        registry.register(provider("hosted", calls))

        when:
        def list = controller.listTools("hosted")
        def call = controller.executeTool("hosted", "echo", [:], [:])
        def servers = controller.listServers()

        then:
        list.statusCode.value() == 200
        (list.body.tools as List).size() == 1
        call.statusCode.value() == 200
        call.body.content == "hosted:echo"
        calls == ["echo"]
        (servers.body.servers as List)*.name == ["hosted"]
    }

    def "a client connection that is not gateway-exposed answers 404 on every route, like an unknown server"() {
        given:
        def calls = []
        registry.registerClient(provider("remote", calls), false)
        registry.registerResource(resources("remote"))

        expect:
        controller.listTools("remote").statusCode.value() == 404
        controller.executeTool("remote", "echo", [:], [:]).statusCode.value() == 404
        controller.listResources("remote").statusCode.value() == 404
        controller.readResource("remote", [uri: "doc://a"], [:]).statusCode.value() == 404
        controller.listTools("remote").statusCode == controller.listTools("no-such-server").statusCode
        controller.listTools("remote").body == controller.listTools("no-such-server").body
        calls.isEmpty()
        (controller.listServers().body.servers as List).isEmpty()
    }

    def "a gateway-exposed client connection is served"() {
        given:
        def calls = []
        registry.registerClient(provider("remote", calls), true)

        when:
        def list = controller.listTools("remote")
        def call = controller.executeTool("remote", "echo", [:], [:])

        then:
        list.statusCode.value() == 200
        call.body.content == "remote:echo"
        calls == ["echo"]
        (controller.listServers().body.servers as List)*.name == ["remote"]
    }

    def "hosted and hidden client servers side by side: only the hosted one is listed"() {
        given:
        registry.register(provider("hosted"))
        registry.registerClient(provider("remote"), false)

        expect:
        (controller.listServers().body.servers as List)*.name == ["hosted"]
        controller.listTools("hosted").statusCode.value() == 200
        controller.listTools("remote").statusCode.value() == 404
    }

    def "a resource-only hosted provider is unaffected"() {
        given:
        registry.registerResource(resources("docs"))

        expect:
        controller.listResources("docs").statusCode.value() == 200
        controller.readResource("docs", [uri: "doc://a"], [:]).body.text == "body"
    }
}
