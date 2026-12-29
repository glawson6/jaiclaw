package io.jaiclaw.mcp.client

import io.jaiclaw.config.McpServerProperties.McpServerEntry
import io.jaiclaw.core.mcp.McpToolProvider
import io.jaiclaw.gateway.mcp.transport.JavaHttpSseTransport
import io.jaiclaw.gateway.mcp.transport.McpTransportFactory
import io.jaiclaw.gateway.mcp.transport.SseMcpToolProvider
import io.jaiclaw.gateway.mcp.transport.WebClientSseTransport
import org.springframework.beans.factory.DisposableBean
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.Unroll

/** SEV-056 / SEV-059: SSE bearer auth, same-origin POST endpoint, malformed tools/list entries. */
class SseTransportSecuritySpec extends Specification {

    @AutoCleanup
    InProcessSseMcpServer server = new InProcessSseMcpServer().start()

    McpToolProvider provider

    def cleanup() {
        if (provider instanceof DisposableBean) (provider as DisposableBean).destroy()
    }

    static McpServerEntry sse(String url, String token) {
        new McpServerEntry("Test", "sse", null, null, url, token, true, null, ["*"], true, null, null, null)
    }

    SseMcpToolProvider connect(String transport, String token) {
        def t = transport == "webclient" ? new WebClientSseTransport(token) : new JavaHttpSseTransport("t", token)
        def p = new SseMcpToolProvider("remote", "Remote", server.sseUrl, t)
        provider = p
        p.connect()
        p
    }

    @Unroll
    def "auth-token is sent as a bearer header on the SSE GET and every POST (#transport)"() {
        when:
        def p = connect(transport, "s3cret")
        p.execute("echo", [text: "hi"], null)

        then:
        server.authorizationHeaders.size() >= 4    // GET + initialize + initialized + tools/list (+ call)
        server.authorizationHeaders.every { it.endsWith(" Bearer s3cret") }
        server.authorizationHeaders.first() == "GET Bearer s3cret"
        server.authorizationHeaders.count { it.startsWith("POST") } >= 3

        where:
        transport << ["webclient", "java"]
    }

    @Unroll
    def "no auth-token sends no Authorization header (#transport)"() {
        when:
        connect(transport, null)

        then:
        server.authorizationHeaders.every { it.endsWith(" none") }

        where:
        transport << ["webclient", "java"]
    }

    def "the transport factory passes auth-token through to the SSE transport"() {
        when:
        provider = McpTransportFactory.create("remote", sse(server.sseUrl, "from-config"))

        then:
        server.authorizationHeaders.every { it.endsWith(" Bearer from-config") }
        server.authorizationHeaders.size() >= 4
    }

    @Unroll
    def "a cross-origin POST endpoint (#endpoint) fails the connection and nothing is POSTed (#transport)"() {
        given:
        server.endpointOverride = endpoint.replace("PORT", String.valueOf(server.port))

        when:
        connect(transport, "s3cret")

        then:
        def e = thrown(Exception)
        e.message.contains("not the origin of the configured url")
        !e.message.contains("s3cret")
        server.authorizationHeaders.every { it.startsWith("GET") }

        where:
        transport   | endpoint
        "java"      | "http://evil.example:9999/message?sessionId=1"
        "java"      | "http://127.0.0.1:1/message?sessionId=1"
        "java"      | "https://127.0.0.1:PORT/message?sessionId=1"
        "java"      | "//evil.example/message"
        "webclient" | "http://evil.example/message"
    }

    def "a same-origin absolute endpoint is accepted"() {
        given:
        server.endpointOverride = "http://127.0.0.1:${server.port}/message?sessionId=1"

        when:
        def p = connect("java", null)

        then:
        p.tools*.name() == ["echo", "fail", "add"]
    }

    def "malformed tools/list entries are skipped instead of failing the connect"() {
        given:
        server.malformedTools = true

        when:
        def p = connect("java", null)

        then:
        p.tools*.name() == ["echo", "fail", "add"]
    }
}
