package io.jaiclaw.autoconfigure

import io.jaiclaw.agent.AgentRuntime
import io.jaiclaw.agent.AgentRuntimeContext
import io.jaiclaw.agent.session.SessionManager
import io.jaiclaw.channel.ChannelRegistry
import io.jaiclaw.core.model.AssistantMessage
import io.jaiclaw.core.model.Session
import io.jaiclaw.core.tenant.TenantGuard
import io.jaiclaw.core.tenant.TenantMode
import io.jaiclaw.core.tenant.TenantProperties
import io.jaiclaw.core.tool.ToolCallback
import io.jaiclaw.core.tool.ToolContext
import io.jaiclaw.core.tool.ToolDefinition
import io.jaiclaw.core.tool.ToolProfile
import io.jaiclaw.core.tool.ToolProfileHolder
import io.jaiclaw.core.tool.ToolResult
import io.jaiclaw.gateway.GatewayService
import io.jaiclaw.security.ApiKeyAuthenticationFilter
import io.jaiclaw.security.ApiKeyStore
import io.jaiclaw.security.ApiKeyToolProfileResolver
import io.jaiclaw.security.ConfigApiKeyStore
import io.jaiclaw.security.RoleToolProfileResolver
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import spock.lang.Specification
import spock.lang.Unroll

import java.util.concurrent.CompletableFuture

/**
 * SEV-065 end to end: API key → {@link ApiKeyAuthenticationFilter} →
 * {@link GatewayService} → the {@link AgentRuntimeContext} handed to
 * {@link AgentRuntime} → the tools {@code AgentRuntime.narrowToRequestProfile}
 * leaves the agent.
 *
 * <p>The point of the finding: a FULL admin key must reach FULL-only tools
 * while an ordinary key on the same deployment stays on the MINIMAL default.
 */
class ApiKeyToolProfileGatewaySpec extends Specification {

    static final String ADMIN_KEY = "jaiclaw_ak_admin00000000000000000000000"
    static final String CODER_KEY = "jaiclaw_ak_coder00000000000000000000000"
    static final String PLAIN_KEY = "jaiclaw_ak_plain000000000000000000000000"

    AgentRuntime agentRuntime = Mock()
    SessionManager sessionManager = Mock() {
        getOrCreate(_, _) >> { String key, String agent -> Session.create("s1", key, agent) }
    }

    GatewayService gateway = GatewayService.builder()
            .agentRuntime(agentRuntime)
            .sessionManager(sessionManager)
            .channelRegistry(new ChannelRegistry())
            .defaultAgentId("default")
            .defaultToolProfile(ToolProfile.MINIMAL)
            .build()

    ApiKeyStore store = new ConfigApiKeyStore([
            new ConfigApiKeyStore.ResolvedApiKey(ADMIN_KEY,
                    new ApiKeyStore.ApiKeyIdentity("admin", "acme", "jaiclaw.admin", ToolProfile.FULL)),
            new ConfigApiKeyStore.ResolvedApiKey(CODER_KEY,
                    new ApiKeyStore.ApiKeyIdentity("coder", "acme", "jaiclaw.coder")),
            new ConfigApiKeyStore.ResolvedApiKey(PLAIN_KEY,
                    new ApiKeyStore.ApiKeyIdentity("plain", "acme", "jaiclaw.user")),
    ])

    ApiKeyToolProfileResolver resolver = new ApiKeyToolProfileResolver(
            new RoleToolProfileResolver(["jaiclaw.coder": "CODING"], "MINIMAL"), ToolProfile.MINIMAL)

    /** The tool set an agent is configured with, before the request profile narrows it. */
    List<ToolCallback> agentTools = [
            tool("web_fetch", [ToolProfile.MINIMAL, ToolProfile.WEBHOOK_SAFE, ToolProfile.CODING, ToolProfile.FULL] as Set),
            tool("file_read", [ToolProfile.MINIMAL, ToolProfile.CODING, ToolProfile.FULL] as Set),
            tool("shell_exec", [ToolProfile.CODING, ToolProfile.FULL] as Set),
            tool("admin_only", [ToolProfile.FULL] as Set),
    ]

    def cleanup() {
        SecurityContextHolder.clearContext()
        ToolProfileHolder.clear()
    }

    @Unroll
    def "#mode-tenant: key '#keyName' reaches AgentRuntime with #expectedProfile and is offered #expectedTools"() {
        given:
        ApiKeyAuthenticationFilter filter = new ApiKeyAuthenticationFilter(
                null, store, tenantGuard, true, null, "X-Tenant-Id")
        filter.setToolProfileResolver(resolver)

        AgentRuntimeContext seen = null
        agentRuntime.run("hello", _ as AgentRuntimeContext) >> { String input, AgentRuntimeContext ctx ->
            seen = ctx
            return CompletableFuture.completedFuture(AssistantMessage.builder().id("r").content("ok").build())
        }
        FilterChain toGateway = { req, res -> gateway.handleSync("api", "acct", "peer", "hello") } as FilterChain

        when:
        filter.doFilterInternal(request(key), Mock(HttpServletResponse), toGateway)

        then:
        seen.toolProfile() == expectedProfile
        AgentRuntime.narrowToRequestProfile(agentTools, seen)*.definition()*.name() == expectedTools

        and: "nothing leaks onto the next request on this thread"
        ToolProfileHolder.get() == null

        where:
        mode     | tenantGuard   | key       | keyName || expectedProfile     | expectedTools
        "single" | singleGuard() | ADMIN_KEY | "admin" || ToolProfile.FULL    | ["web_fetch", "file_read", "shell_exec", "admin_only"]
        "single" | singleGuard() | CODER_KEY | "coder" || ToolProfile.CODING  | ["web_fetch", "file_read", "shell_exec"]
        "single" | singleGuard() | PLAIN_KEY | "plain" || ToolProfile.MINIMAL | ["web_fetch", "file_read"]
        "multi"  | multiGuard()  | ADMIN_KEY | "admin" || ToolProfile.FULL    | ["web_fetch", "file_read", "shell_exec", "admin_only"]
        "multi"  | multiGuard()  | CODER_KEY | "coder" || ToolProfile.CODING  | ["web_fetch", "file_read", "shell_exec"]
        "multi"  | multiGuard()  | PLAIN_KEY | "plain" || ToolProfile.MINIMAL | ["web_fetch", "file_read"]
    }

    def "two keys on one deployment: the admin key's FULL does not widen the default for the other"() {
        given:
        ApiKeyAuthenticationFilter filter = new ApiKeyAuthenticationFilter(
                null, store, singleGuard(), true, null, "X-Tenant-Id")
        filter.setToolProfileResolver(resolver)
        List<ToolProfile> seen = []
        agentRuntime.run("hello", _ as AgentRuntimeContext) >> { String input, AgentRuntimeContext ctx ->
            seen << ctx.toolProfile()
            return CompletableFuture.completedFuture(AssistantMessage.builder().id("r").content("ok").build())
        }
        FilterChain toGateway = { req, res -> gateway.handleSync("api", "acct", "peer", "hello") } as FilterChain

        when: "admin, then plain, on the same thread"
        filter.doFilterInternal(request(ADMIN_KEY), Mock(HttpServletResponse), toGateway)
        filter.doFilterInternal(request(PLAIN_KEY), Mock(HttpServletResponse), toGateway)

        then:
        seen == [ToolProfile.FULL, ToolProfile.MINIMAL]
    }

    private static TenantGuard singleGuard() {
        return new TenantGuard(TenantProperties.DEFAULT)
    }

    private static TenantGuard multiGuard() {
        return new TenantGuard(new TenantProperties(TenantMode.MULTI, "acme", false))
    }

    private HttpServletRequest request(String apiKey) {
        Mock(HttpServletRequest) {
            getRequestURI() >> "/api/chat"
            getHeader("X-API-Key") >> apiKey
            getHeader("X-Tenant-Id") >> "acme"
            getParameter("api_key") >> null
        }
    }

    private static ToolCallback tool(String name, Set<ToolProfile> profiles) {
        ToolDefinition definition = new ToolDefinition(name, "d", "s", "{}", profiles)
        return new ToolCallback() {
            @Override ToolDefinition definition() { return definition }
            @Override ToolResult execute(Map<String, Object> parameters, ToolContext context) { return null }
        }
    }
}
