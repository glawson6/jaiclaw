package io.jaiclaw.gateway.mcp.transport

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.jaiclaw.core.mcp.McpToolDefinition
import spock.lang.Specification
import tools.jackson.databind.ObjectMapper

import java.nio.charset.StandardCharsets

class HttpMcpToolProviderSpec extends Specification {

    def "returns configured server name"() {
        given:
        def provider = new HttpMcpToolProvider("test-server", "Test server", "http://localhost:3000", null)

        expect:
        provider.getServerName() == "test-server"
    }

    def "returns configured description"() {
        given:
        def provider = new HttpMcpToolProvider("test-server", "My test server", "http://localhost:3000", null)

        expect:
        provider.getServerDescription() == "My test server"
    }

    def "uses server name as description when description is null"() {
        given:
        def provider = new HttpMcpToolProvider("test-server", null, "http://localhost:3000", null)

        expect:
        provider.getServerDescription() == "test-server"
    }

    def "returns empty tool list before initialization"() {
        given:
        def provider = new HttpMcpToolProvider("test-server", "Test", "http://localhost:3000", null)

        expect:
        provider.getTools().isEmpty()
    }

    def "execute returns error when server is unreachable"() {
        given:
        def provider = new HttpMcpToolProvider("test-server", "Test", "http://localhost:19999", null)

        when:
        def result = provider.execute("some-tool", [:], null)

        then:
        result.isError()
        result.content().contains("Tool execution failed")
    }

    /** Minimal streamable-HTTP MCP server; tools/list includes malformed entries. */
    static HttpServer jsonRpcServer(Map<String, Object> toolsListResult, int status = 200, String errorBody = null) {
        def mapper = new ObjectMapper()
        def server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/mcp") { HttpExchange ex ->
            def req = mapper.readTree(ex.requestBody.readAllBytes())
            if (!req.has("id")) {
                ex.sendResponseHeaders(202, -1); ex.close(); return
            }
            if (status != 200) {
                byte[] b = errorBody.getBytes(StandardCharsets.UTF_8)
                ex.sendResponseHeaders(status, b.length); ex.responseBody.write(b); ex.close(); return
            }
            def method = req.get("method").asText()
            def result = method == "tools/list" ? toolsListResult : [protocolVersion: "2024-11-05", capabilities: [:]]
            byte[] body = mapper.writeValueAsString([jsonrpc: "2.0", id: req.get("id").asInt(), result: result])
                    .getBytes(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.responseHeaders.add("Mcp-Session-Id", "sess-123")
            ex.sendResponseHeaders(200, body.length)
            ex.responseBody.write(body)
            ex.close()
        }
        server.start()
        server
    }

    def "a tools/list entry with no or blank name is skipped instead of failing initialize"() {
        given:
        def server = jsonRpcServer([tools: [
                [description: "nameless"],
                [name: "", description: "blank"],
                [name: null],
                [name: "ok", description: "fine", inputSchema: [type: "object"]],
                [name: ["array"]]
        ]])
        def provider = new HttpMcpToolProvider("s", "S", "http://127.0.0.1:${server.address.port}/mcp", null)

        when:
        provider.initialize()

        then:
        provider.tools*.name() == ["ok"]
        provider.tools[0].inputSchema() == '{"type":"object"}'

        cleanup:
        server?.stop(0)
    }

    def "error bodies are truncated to 512 chars for logging"() {
        expect:
        HttpMcpToolProvider.truncate(null) == ""
        HttpMcpToolProvider.truncate("short") == "short"
        HttpMcpToolProvider.truncate("x" * 600).startsWith("x" * 512)
        HttpMcpToolProvider.truncate("x" * 600).length() < 600
        !HttpMcpToolProvider.truncate("x" * 600).contains("x" * 513)
    }

    def "an HTTP error fails initialize with the status only"() {
        given:
        def server = jsonRpcServer([:], 500, "boom " * 500)
        def provider = new HttpMcpToolProvider("s", "S", "http://127.0.0.1:${server.address.port}/mcp", "tok")

        when:
        provider.initialize()

        then:
        def e = thrown(Exception)
        e.message == "HTTP MCP request failed with status 500"

        cleanup:
        server?.stop(0)
    }
}

