package io.jaiclaw.mcp.client

import io.jaiclaw.config.McpServerProperties.McpServerEntry
import io.jaiclaw.core.tool.ToolContext
import io.jaiclaw.core.tool.ToolResult
import io.jaiclaw.gateway.mcp.McpServerConfigBootstrap
import io.jaiclaw.gateway.mcp.McpServerRegistry
import io.jaiclaw.gateway.mcp.transport.JavaHttpSseTransport
import io.jaiclaw.gateway.mcp.transport.McpConnectionLossAware
import io.jaiclaw.gateway.mcp.transport.McpTransportFactory
import io.jaiclaw.gateway.mcp.transport.SseMcpToolProvider
import io.jaiclaw.tools.ToolRegistry
import spock.lang.Specification
import spock.lang.Unroll
import spock.util.concurrent.PollingConditions

import java.time.Duration

/**
 * Real SSE round trip: in-process MCP server ← SseMcpToolProvider ← bootstrap ← registrar
 * → ToolRegistry → RemoteMcpToolCallback.execute → tools/call.
 */
class RemoteMcpEndToEndSpec extends Specification {

    def ctx = new ToolContext("agent", "agent:test:acct:peer", "s1", "/tmp")
    def toolRegistry = new ToolRegistry()
    def registry = new McpServerRegistry()

    static McpServerEntry sse(String url, String prefix = null, List<String> tools = ["*"]) {
        new McpServerEntry("Test", "sse", null, null, url, null, true, prefix, tools, true, null, null, null)
    }

    def "lists remote tools and calls them through the agent ToolCallback (default transport)"() {
        given:
        def server = new InProcessSseMcpServer().start()
        def bootstrap = new McpServerConfigBootstrap(["remote": sse(server.sseUrl, "r_")], registry,
                [new RemoteMcpToolRegistrar(toolRegistry)], McpReconnectPolicy.DISABLED, McpTransportFactory::create)

        when:
        bootstrap.afterSingletonsInstantiated()

        then: "tools/list produced prefixed agent tools with the remote schema"
        toolRegistry.toolNames() == ["r_echo", "r_fail", "r_add"] as Set
        def echo = toolRegistry.resolve("r_echo").get()
        echo.definition().description() == "Echo the text back"
        echo.definition().inputSchema().contains('"required":["text"]')

        when: "the agent calls the tool"
        def ok = echo.execute([text: "hello"], ctx)
        def sum = toolRegistry.resolve("r_add").get().execute([a: 2, b: 3], ctx)
        def err = toolRegistry.resolve("r_fail").get().execute([:], ctx)

        then: "tools/call is sent with the remote name and results are mapped"
        (ok as ToolResult.Success).content() == "hello"
        (sum as ToolResult.Success).content() == "5.0"
        err instanceof ToolResult.Error
        (err as ToolResult.Error).message() == "boom: remote failure"
        server.calledTools == ["echo", "add", "fail"]

        cleanup:
        bootstrap?.destroy()
        server?.close()
    }

    def "works over the plain java.net.http transport with an allow-list"() {
        given:
        def server = new InProcessSseMcpServer().start()
        McpProviderFactory javaHttp = { String name, McpServerEntry cfg ->
            def p = new SseMcpToolProvider(name, cfg.description(), cfg.url(), new JavaHttpSseTransport(name))
            p.connect()
            p
        }
        def bootstrap = new McpServerConfigBootstrap(["remote": sse(server.sseUrl, null, ["echo"])], registry,
                [new RemoteMcpToolRegistrar(toolRegistry)], McpReconnectPolicy.DISABLED, javaHttp)

        when:
        bootstrap.afterSingletonsInstantiated()

        then:
        toolRegistry.toolNames() == ["echo"] as Set
        (toolRegistry.resolve("echo").get().execute([text: "hi"], ctx) as ToolResult.Success).content() == "hi"

        cleanup:
        bootstrap?.destroy()
        server?.close()
    }

    def "server down at startup: tools appear once it comes up"() {
        given: "a port with nothing listening yet"
        int port = new ServerSocket(0).withCloseable { it.localPort }
        def url = "http://127.0.0.1:${port}/sse"
        def policy = new McpReconnectPolicy(true, Duration.ofMillis(100), Duration.ofMillis(300), 0)
        def bootstrap = new McpServerConfigBootstrap(["late": sse(url, "late_")], registry,
                [new RemoteMcpToolRegistrar(toolRegistry)], policy, McpTransportFactory::create)
        InProcessSseMcpServer server = null

        when:
        bootstrap.afterSingletonsInstantiated()

        then:
        toolRegistry.size() == 0

        when: "the server starts"
        Thread.sleep(250)
        server = new InProcessSseMcpServer(port).start()

        then: "the background retry connects and bridges the tools"
        new PollingConditions(timeout: 10, delay: 0.1).eventually {
            assert toolRegistry.contains("late_echo")
        }
        (toolRegistry.resolve("late_echo").get().execute([text: "back"], ctx) as ToolResult.Success).content() == "back"

        cleanup:
        bootstrap?.destroy()
        server?.close()
    }

    static final McpProviderFactory JAVA_HTTP = { String name, McpServerEntry cfg ->
        def p = new SseMcpToolProvider(name, cfg.description(), cfg.url(), new JavaHttpSseTransport(name))
        try {
            p.connect()
        } catch (Exception e) {
            p.destroy()
            throw e
        }
        p
    }

    @Unroll
    def "SSE stream dropped after connect: calls fail fast while down, tools work again after restart (#transport)"() {
        given: "a connected server"
        def server = new InProcessSseMcpServer().start()
        int port = server.port
        def policy = new McpReconnectPolicy(true, Duration.ofMillis(100), Duration.ofMillis(300), 0)
        def bootstrap = new McpServerConfigBootstrap(["remote": sse(server.sseUrl, "r_")], registry,
                [new RemoteMcpToolRegistrar(toolRegistry)], policy, factory)
        bootstrap.afterSingletonsInstantiated()
        def firstProvider = registry.get("remote").get()
        def poll = new PollingConditions(timeout: 15, delay: 0.1)
        InProcessSseMcpServer restarted = null

        expect:
        (toolRegistry.resolve("r_echo").get().execute([text: "one"], ctx) as ToolResult.Success).content() == "one"

        when: "the server goes away"
        server.close()

        then: "the client notices the dropped stream"
        poll.eventually {
            assert (firstProvider as McpConnectionLossAware).connectionLost
        }

        when: "the agent calls a tool during the outage"
        long t0 = System.currentTimeMillis()
        def during = toolRegistry.resolve("r_echo").get().execute([text: "lost"], ctx)

        then: "it gets a clear error immediately instead of hanging"
        during instanceof ToolResult.Error
        (during as ToolResult.Error).message() == "MCP server 'remote' is reconnecting"
        System.currentTimeMillis() - t0 < 2000

        when: "the server comes back on the same port"
        Thread.sleep(400)   // let a few reconnect attempts fail first
        restarted = new InProcessSseMcpServer(port).start()

        then: "the bootstrap reconnects, re-registers the tools and calls work again"
        poll.eventually {
            def current = registry.get("remote").get()
            assert !current.is(firstProvider)
            assert !(current as McpConnectionLossAware).connectionLost
            def r = toolRegistry.resolve("r_echo").get().execute([text: "two"], ctx)
            assert r instanceof ToolResult.Success
            assert (r as ToolResult.Success).content() == "two"
        }
        (toolRegistry.resolve("r_add").get().execute([a: 1, b: 2], ctx) as ToolResult.Success).content() == "3.0"
        restarted.calledTools.contains("echo")
        toolRegistry.toolNames() == ["r_echo", "r_fail", "r_add"] as Set

        cleanup:
        bootstrap?.destroy()
        server?.close()
        restarted?.close()

        where:
        transport              | factory
        "default (WebClient)"  | (McpTransportFactory::create as McpProviderFactory)
        "java.net.http"        | JAVA_HTTP
    }
}
