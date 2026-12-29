package io.jaiclaw.gateway.mcp

import io.jaiclaw.config.McpServerProperties.McpServerEntry
import io.jaiclaw.core.mcp.McpToolDefinition
import io.jaiclaw.core.mcp.McpToolProvider
import io.jaiclaw.core.mcp.McpToolResult
import io.jaiclaw.core.tenant.TenantContext
import io.jaiclaw.gateway.mcp.transport.McpConnectionLossAware
import io.jaiclaw.mcp.client.McpProviderFactory
import io.jaiclaw.mcp.client.McpReconnectPolicy
import io.jaiclaw.mcp.client.McpServerConnectionListener
import org.springframework.beans.factory.DisposableBean
import spock.lang.Specification

import java.util.function.Consumer

/** SEV-055: gateway visibility of client connections and the provider-layer tools allow-list. */
class ClientConnectionExposureSpec extends Specification {

    static McpServerEntry entry(List<String> tools, Boolean exposeViaGateway = null) {
        new McpServerEntry("d", "sse", null, null, "http://localhost:1/sse", null, true,
                null, tools, true, null, null, exposeViaGateway)
    }

    static class StubProvider implements McpToolProvider, McpConnectionLossAware, DisposableBean {
        final String name
        final List<String> calls = []
        boolean destroyed
        Consumer<String> lossListener
        StubProvider(String name) { this.name = name }
        String getServerName() { name }
        String getServerDescription() { name }
        List<McpToolDefinition> getTools() {
            ["echo", "add", "delete_all"].collect { new McpToolDefinition(it, it, '{"type":"object"}') }
        }
        McpToolResult execute(String tool, Map<String, Object> args, TenantContext t) {
            calls << tool
            McpToolResult.success(tool)
        }
        void onConnectionLost(Consumer<String> listener) { lossListener = listener }
        boolean isConnectionLost() { false }
        void destroy() { destroyed = true }
    }

    def "hosted providers are always gateway-visible; client connections only when exposed"() {
        given:
        def registry = new McpServerRegistry()
        registry.register(new StubProvider("hosted"))
        registry.registerClient(new StubProvider("hidden"), false)
        registry.registerClient(new StubProvider("shared"), true)

        expect:
        registry.serverNames() as Set == ["hosted", "hidden", "shared"] as Set
        registry.gatewayServerNames() as Set == ["hosted", "shared"] as Set
        registry.getForGateway("hosted").isPresent()
        registry.getForGateway("hidden").isEmpty()
        registry.getForGateway("shared").isPresent()
        !registry.hasGatewayToolProvider("hidden")
        registry.getResourceProviderForGateway("hidden").isEmpty()
        registry.get("hidden").isPresent()          // internal lookups are unaffected
        registry.isClientConnection("hidden")
        !registry.isClientConnection("hosted")
        registry.getForGateway("unknown").isEmpty()
    }

    def "the allow-list decorator filters tools/list and refuses calls to other tools"() {
        given:
        def raw = new StubProvider("calendar")
        def wrapped = AllowListMcpToolProvider.wrap(raw, entry(["echo", "add"]))

        when:
        def refused = wrapped.execute("delete_all", [:], null)
        def allowed = wrapped.execute("echo", [:], null)

        then:
        wrapped instanceof AllowListMcpToolProvider
        wrapped.tools*.name() == ["echo", "add"]
        refused.isError()
        refused.content() == "Unknown tool: delete_all"
        !allowed.isError()
        raw.calls == ["echo"]
    }

    def "an empty allow-list exposes nothing; [*] is not decorated at all"() {
        given:
        def raw = new StubProvider("calendar")

        expect:
        AllowListMcpToolProvider.wrap(raw, entry([])).tools.isEmpty()
        AllowListMcpToolProvider.wrap(raw, entry([])).execute("echo", [:], null).isError()
        AllowListMcpToolProvider.wrap(raw, entry(["*"])).is(raw)
    }

    def "the decorator delegates connection-loss and close"() {
        given:
        def raw = new StubProvider("calendar")
        def wrapped = AllowListMcpToolProvider.wrap(raw, entry(["echo"])) as AllowListMcpToolProvider
        Consumer<String> listener = { String r -> }

        when:
        wrapped.onConnectionLost(listener)
        wrapped.destroy()

        then:
        raw.lossListener.is(listener)
        raw.destroyed
        !wrapped.connectionLost
        wrapped.delegate().is(raw)
    }

    def "the bootstrap registers client connections, decorated, with their gateway exposure"() {
        given:
        def registry = new McpServerRegistry()
        def announced = [:]
        McpServerConnectionListener listener = { String n, McpServerEntry c, McpToolProvider p -> announced[n] = p }
        McpProviderFactory factory = { String n, McpServerEntry c -> new StubProvider(n) }
        def bootstrap = new McpServerConfigBootstrap(
                ["private": entry(["echo"]), "public": entry(["*"], true)],
                registry, [listener], McpReconnectPolicy.DISABLED, factory)

        when:
        bootstrap.afterSingletonsInstantiated()

        then:
        registry.isClientConnection("private")
        registry.isClientConnection("public")
        registry.getForGateway("private").isEmpty()
        registry.getForGateway("public").isPresent()
        registry.get("private").get().tools*.name() == ["echo"]
        registry.get("public").get().tools*.name() == ["echo", "add", "delete_all"]
        announced["private"].is(registry.get("private").get())

        cleanup:
        bootstrap?.destroy()
    }
}
