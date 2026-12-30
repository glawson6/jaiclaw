package io.jaiclaw.mcp.client

import io.jaiclaw.config.McpServerProperties.McpServerEntry
import io.jaiclaw.core.mcp.McpToolDefinition
import io.jaiclaw.core.mcp.McpToolProvider
import io.jaiclaw.core.mcp.McpToolResult
import io.jaiclaw.core.tenant.TenantContext
import io.jaiclaw.gateway.mcp.McpServerConfigBootstrap
import io.jaiclaw.gateway.mcp.McpServerRegistry
import io.jaiclaw.gateway.mcp.transport.McpConnectionLossAware
import org.springframework.beans.factory.DisposableBean
import io.jaiclaw.tools.ToolRegistry
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer

class McpServerConfigBootstrapRetrySpec extends Specification {

    static final McpReconnectPolicy FAST = new McpReconnectPolicy(true, Duration.ofMillis(50), Duration.ofMillis(200), 0)

    def conditions = new PollingConditions(timeout: 5, delay: 0.05)
    def registry = new McpServerRegistry()
    def toolRegistry = new ToolRegistry()
    def registrar = new RemoteMcpToolRegistrar(toolRegistry)

    static McpServerEntry sse(String url = "http://localhost:1/sse", Map opts = [:]) {
        new McpServerEntry("d", "sse", null, null, url, null, opts.enabled == null ? true : opts.enabled,
                opts.prefix as String, ["*"], true, null, null, null)
    }

    static McpToolProvider provider(String name, List<String> tools) {
        new McpToolProvider() {
            String getServerName() { name }
            String getServerDescription() { name }
            List<McpToolDefinition> getTools() { tools.collect { new McpToolDefinition(it, it, '{"type":"object"}') } }
            McpToolResult execute(String t, Map<String, Object> a, TenantContext c) { McpToolResult.success(t) }
        }
    }

    def "a server that is down at startup is retried in the background and bridged when it comes up"() {
        given: "a factory that fails twice before connecting"
        def attempts = new AtomicInteger()
        McpProviderFactory factory = { String name, McpServerEntry cfg ->
            if (attempts.incrementAndGet() < 3) throw new java.net.ConnectException("Connection refused")
            provider(name, ["create_event"])
        }
        def bootstrap = new McpServerConfigBootstrap(["calendar": sse("u", [prefix: "cal_"])], registry,
                [registrar], FAST, factory)

        when:
        bootstrap.afterSingletonsInstantiated()

        then: "startup is not blocked or failed"
        noExceptionThrown()
        !registry.hasToolProvider("calendar")

        and: "the background retry eventually registers the server and its tools"
        conditions.eventually {
            assert registry.hasToolProvider("calendar")
            assert toolRegistry.contains("cal_create_event")
        }
        attempts.get() == 3

        cleanup:
        bootstrap.destroy()
    }

    def "configuration errors are not retried"() {
        given:
        def attempts = new AtomicInteger()
        McpProviderFactory factory = { String n, McpServerEntry c ->
            attempts.incrementAndGet(); throw new IllegalArgumentException("requires a url")
        }
        def bootstrap = new McpServerConfigBootstrap(["bad": sse()], registry, [registrar], FAST, factory)

        when:
        bootstrap.afterSingletonsInstantiated()
        Thread.sleep(400)

        then:
        attempts.get() == 1

        cleanup:
        bootstrap.destroy()
    }

    def "maxAttempts bounds the retries"() {
        given:
        def attempts = new AtomicInteger()
        McpProviderFactory factory = { String n, McpServerEntry c ->
            attempts.incrementAndGet(); throw new java.io.IOException("down")
        }
        def policy = new McpReconnectPolicy(true, Duration.ofMillis(20), Duration.ofMillis(20), 3)
        def bootstrap = new McpServerConfigBootstrap(["calendar": sse()], registry, [registrar], policy, factory)

        when:
        bootstrap.afterSingletonsInstantiated()
        Thread.sleep(500)

        then:
        attempts.get() == 3

        cleanup:
        bootstrap.destroy()
    }

    def "retry disabled means a single attempt (pre-2.0.0 behaviour)"() {
        given:
        def attempts = new AtomicInteger()
        McpProviderFactory factory = { String n, McpServerEntry c ->
            attempts.incrementAndGet(); throw new java.io.IOException("down")
        }
        def bootstrap = new McpServerConfigBootstrap(["calendar": sse()], registry, [registrar],
                McpReconnectPolicy.DISABLED, factory)

        when:
        bootstrap.afterSingletonsInstantiated()
        Thread.sleep(200)

        then:
        attempts.get() == 1
        !registry.hasToolProvider("calendar")
    }

    def "destroy stops pending retries"() {
        given:
        def attempts = new AtomicInteger()
        McpProviderFactory factory = { String n, McpServerEntry c ->
            attempts.incrementAndGet(); throw new java.io.IOException("down")
        }
        def policy = new McpReconnectPolicy(true, Duration.ofMillis(300), Duration.ofMillis(300), 0)
        def bootstrap = new McpServerConfigBootstrap(["calendar": sse()], registry, [registrar], policy, factory)

        when:
        bootstrap.afterSingletonsInstantiated()
        bootstrap.destroy()
        Thread.sleep(500)

        then:
        attempts.get() == 1
    }

    def "disabled servers are skipped and a failing listener does not break registration"() {
        given:
        McpServerConnectionListener broken = { n, c, p -> throw new RuntimeException("listener bug") }
        McpProviderFactory factory = { String n, McpServerEntry c -> provider(n, ["t"]) }
        def bootstrap = new McpServerConfigBootstrap(
                ["on": sse(), "off": sse("u", [enabled: false])], registry, [broken, registrar], FAST, factory)

        when:
        bootstrap.afterSingletonsInstantiated()

        then:
        registry.hasToolProvider("on")
        !registry.hasToolProvider("off")
        toolRegistry.contains("t")
        bootstrap.connectedServers() == ["on"]
    }

    def "reconnect policy backs off exponentially up to the cap"() {
        given:
        def p = new McpReconnectPolicy(true, Duration.ofSeconds(1), Duration.ofSeconds(5), 0)

        expect:
        p.nextDelay(Duration.ofSeconds(1)) == Duration.ofSeconds(2)
        p.nextDelay(Duration.ofSeconds(2)) == Duration.ofSeconds(4)
        p.nextDelay(Duration.ofSeconds(4)) == Duration.ofSeconds(5)
    }

    /** A provider whose connection can be "dropped" by the test. */
    static class DroppableProvider implements McpToolProvider, McpConnectionLossAware, DisposableBean {
        final String name
        final List<String> tools
        volatile Consumer<String> listener
        volatile boolean lost
        volatile boolean destroyed

        DroppableProvider(String name, List<String> tools) { this.name = name; this.tools = tools }

        String getServerName() { name }
        String getServerDescription() { name }
        List<McpToolDefinition> getTools() { tools.collect { new McpToolDefinition(it, it, '{"type":"object"}') } }
        McpToolResult execute(String t, Map<String, Object> a, TenantContext c) {
            lost ? McpToolResult.error("MCP server '${name}' is reconnecting".toString()) : McpToolResult.success(t)
        }
        void onConnectionLost(Consumer<String> l) { listener = l; if (lost) l.accept("already lost") }
        boolean isConnectionLost() { lost }
        void drop() { lost = true; listener?.accept("SSE stream ended") }
        void destroy() { destroyed = true }
    }

    def "a connection dropped after connect is re-established and re-announced to the listeners"() {
        given: "the first connect works, the next two attempts fail, then it works again"
        def created = new CopyOnWriteArrayList<DroppableProvider>()
        def attempts = new AtomicInteger()
        McpProviderFactory factory = { String name, McpServerEntry cfg ->
            int n = attempts.incrementAndGet()
            if (n == 2 || n == 3) throw new java.net.ConnectException("Connection refused")
            def p = new DroppableProvider(name, n == 1 ? ["old_tool"] : ["new_tool"])
            created << p
            p
        }
        def bootstrap = new McpServerConfigBootstrap(["calendar": sse("u", [prefix: "cal_"])], registry,
                [registrar], FAST, factory)
        bootstrap.afterSingletonsInstantiated()

        expect:
        toolRegistry.contains("cal_old_tool")

        when: "the stream drops"
        created[0].drop()

        then: "the old provider is closed and calls report the reconnect"
        conditions.eventually { assert created[0].destroyed }
        toolRegistry.resolve("cal_old_tool").map { it.execute([:], null) }
                .map { it instanceof io.jaiclaw.core.tool.ToolResult.Error ? it.message() : null }
                .orElse(null) in [null, "MCP server 'calendar' is reconnecting"]

        and: "the backoff path reconnects and the registrar replaces the server's tools"
        conditions.eventually {
            assert attempts.get() == 4
            assert registry.get("calendar").get().is(created[1])
            assert toolRegistry.contains("cal_new_tool")
            assert !toolRegistry.contains("cal_old_tool")
        }

        when: "the new connection drops too"
        created[1].drop()

        then: "it reconnects again"
        conditions.eventually {
            assert created.size() == 3
            assert registry.get("calendar").get().is(created[2])
        }

        cleanup:
        bootstrap.destroy()
    }

    def "a drop with reconnect disabled does not reconnect"() {
        given:
        def attempts = new AtomicInteger()
        DroppableProvider first = null
        McpProviderFactory factory = { String name, McpServerEntry cfg ->
            attempts.incrementAndGet()
            first = new DroppableProvider(name, ["t"])
        }
        def bootstrap = new McpServerConfigBootstrap(["calendar": sse()], registry, [registrar],
                McpReconnectPolicy.DISABLED, factory)
        bootstrap.afterSingletonsInstantiated()

        when:
        first.drop()
        Thread.sleep(300)

        then:
        attempts.get() == 1
        registry.get("calendar").get().is(first)

        cleanup:
        bootstrap.destroy()
    }

    def "a drop of a provider that was already lost before the listener attached still reconnects"() {
        given:
        def attempts = new AtomicInteger()
        McpProviderFactory factory = { String name, McpServerEntry cfg ->
            def p = new DroppableProvider(name, ["t"])
            if (attempts.incrementAndGet() == 1) p.lost = true   // dropped during connect
            p
        }
        def bootstrap = new McpServerConfigBootstrap(["calendar": sse()], registry, [registrar], FAST, factory)

        when:
        bootstrap.afterSingletonsInstantiated()

        then:
        conditions.eventually {
            assert attempts.get() == 2
            assert !(registry.get("calendar").get() as DroppableProvider).lost
        }

        cleanup:
        bootstrap.destroy()
    }

    def "destroy during a reconnect loop stops it"() {
        given:
        def attempts = new AtomicInteger()
        DroppableProvider first = null
        McpProviderFactory factory = { String name, McpServerEntry cfg ->
            if (attempts.incrementAndGet() > 1) throw new java.io.IOException("down")
            first = new DroppableProvider(name, ["t"])
        }
        def policy = new McpReconnectPolicy(true, Duration.ofMillis(200), Duration.ofMillis(200), 0)
        def bootstrap = new McpServerConfigBootstrap(["calendar": sse()], registry, [registrar], policy, factory)
        bootstrap.afterSingletonsInstantiated()

        when:
        first.drop()
        bootstrap.destroy()
        Thread.sleep(500)

        then:
        attempts.get() == 1
    }
}
