package io.jaiclaw.security

import ch.qos.logback.classic.Logger as LogbackLogger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.jaiclaw.core.tenant.TenantGuard
import io.jaiclaw.core.tenant.TenantMode
import io.jaiclaw.core.tenant.TenantProperties
import io.jaiclaw.core.tool.ToolProfile
import io.jaiclaw.core.tool.ToolProfileHolder
import io.jaiclaw.security.actuator.ApiKeyActuatorConfiguration
import io.jaiclaw.security.actuator.ApiKeyActuatorEndpoint
import io.jaiclaw.security.authn.JaiClawAuthentication
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration
import org.springframework.boot.test.context.runner.WebApplicationContextRunner
import org.springframework.security.core.context.SecurityContextHolder
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

import java.nio.file.Path

/**
 * SEV-065 (1.5.0): a tool profile per API key.
 *
 * <p>Before 1.5.0 every key authenticated with no profile, so one key that needed
 * FULL forced jaiclaw.security.default-tool-profile to FULL for every caller.
 */
class ApiKeyToolProfileSpec extends Specification {

    static final String ADMIN_KEY = "jaiclaw_ak_admin00000000000000000000000"
    static final String OPS_KEY = "jaiclaw_ak_ops0000000000000000000000000"
    static final String PLAIN_KEY = "jaiclaw_ak_plain000000000000000000000000"
    static final String LEGACY_KEY = "jaiclaw_ak_legacy00000000000000000000000"

    @TempDir
    Path tempDir

    FilterChain chain = Mock(FilterChain)

    def cleanup() {
        SecurityContextHolder.clearContext()
        ToolProfileHolder.clear()
    }

    private WebApplicationContextRunner web() {
        return new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        SecurityAutoConfiguration,
                        JaiClawSecurityAutoConfiguration,
                        ApiKeyActuatorConfiguration))
                .withPropertyValues("jaiclaw.security.api-key-file=${tempDir.resolve('api-key')}")
    }

    /** admin: explicit FULL; ops: no profile, role mapped to CODING; plain: neither. */
    private static final List<String> THREE_KEYS = [
            "jaiclaw.security.api-keys[0].name=admin",
            "jaiclaw.security.api-keys[0].key=${ADMIN_KEY}",
            "jaiclaw.security.api-keys[0].tenant-id=acme",
            "jaiclaw.security.api-keys[0].role=jaiclaw.user",
            "jaiclaw.security.api-keys[0].tool-profile=full",
            "jaiclaw.security.api-keys[1].name=ops",
            "jaiclaw.security.api-keys[1].key=${OPS_KEY}",
            "jaiclaw.security.api-keys[1].tenant-id=acme",
            "jaiclaw.security.api-keys[1].role=jaiclaw.ops",
            "jaiclaw.security.api-keys[2].name=plain",
            "jaiclaw.security.api-keys[2].key=${PLAIN_KEY}",
            "jaiclaw.security.api-keys[2].tenant-id=acme",
            "jaiclaw.security.api-keys[2].role=jaiclaw.viewer",
            "jaiclaw.security.role-mapping.role-to-profile[jaiclaw.ops]=CODING",
            // A mapping for the admin key's role too — the key's own tool-profile must win.
            "jaiclaw.security.role-mapping.role-to-profile[jaiclaw.user]=MESSAGING",
    ]*.toString()

    // ── binding and validation ──────────────────────────────────────────────

    def "tool-profile binds onto the entry and into the stored identity"() {
        expect:
        web().withPropertyValues(THREE_KEYS as String[]).run { ctx ->
            assert ctx.startupFailure == null
            List<ApiKeyEntry> entries = ctx.getBean(JaiClawSecurityProperties).apiKeys()
            assert entries*.toolProfile() == ["full", null, null]
            assert entries[0].parsedToolProfile() == ToolProfile.FULL

            ApiKeyStore store = ctx.getBean(ApiKeyStore)
            assert store.findByKey(ADMIN_KEY).get().toolProfile() == ToolProfile.FULL
            assert store.findByKey(OPS_KEY).get().toolProfile() == null
        }
    }

    def "a blank tool-profile is treated as absent"() {
        expect:
        web().withPropertyValues(
                "jaiclaw.security.api-keys[0].name=blank",
                "jaiclaw.security.api-keys[0].key=${PLAIN_KEY}",
                "jaiclaw.security.api-keys[0].role=jaiclaw.user",
                "jaiclaw.security.api-keys[0].tool-profile=  ").run { ctx ->
            assert ctx.startupFailure == null
            assert ctx.getBean(JaiClawSecurityProperties).apiKeys()[0].toolProfile() == null
        }
    }

    @Unroll
    def "tool-profile '#value' parses to #expected"() {
        expect:
        new ApiKeyEntry("k", "x", null, null, "r", value).parsedToolProfile() == expected

        where:
        value          || expected
        "FULL"         || ToolProfile.FULL
        "coding"       || ToolProfile.CODING
        " Minimal "    || ToolProfile.MINIMAL
        "webhook-safe" || ToolProfile.WEBHOOK_SAFE
        "WEBHOOK_SAFE" || ToolProfile.WEBHOOK_SAFE
        null           || null
    }

    def "an invalid tool-profile fails startup, naming the key and the bad value"() {
        expect:
        web().withPropertyValues(
                "jaiclaw.security.api-keys[0].name=typo-key",
                "jaiclaw.security.api-keys[0].key=${PLAIN_KEY}",
                "jaiclaw.security.api-keys[0].role=jaiclaw.user",
                "jaiclaw.security.api-keys[0].tool-profile=FULLL").run { ctx ->
            assert ctx.startupFailure != null
            String message = rootStateMessage(ctx.startupFailure)
            assert message.contains("'typo-key'")
            assert message.contains("'FULLL'")
            assert message.contains("tool-profile")
            assert !message.contains(PLAIN_KEY)
        }
    }

    def "role-mapping binds from properties, including dotted role names"() {
        expect:
        web().withPropertyValues(
                "jaiclaw.security.role-mapping.role-to-profile[jaiclaw.ops]=CODING",
                "jaiclaw.security.role-mapping.role-to-profile.plain=FULL",
                "jaiclaw.security.role-mapping.default-profile=MESSAGING").run { ctx ->
            JaiClawSecurityProperties.RoleMappingProperties mapping =
                    ctx.getBean(JaiClawSecurityProperties).roleMapping()
            assert mapping.roleToProfile() == ["jaiclaw.ops": "CODING", plain: "FULL"]
            assert mapping.defaultProfile() == "MESSAGING"
        }
    }

    def "jwt properties bind too — the sibling nested record had the same public no-arg constructor"() {
        expect:
        web().withPropertyValues(
                "jaiclaw.security.jwt.issuer=https://issuer.example",
                "jaiclaw.security.jwt.role-claim=groups").run { ctx ->
            JaiClawSecurityProperties.JwtProperties jwt = ctx.getBean(JaiClawSecurityProperties).jwt()
            assert jwt.issuer() == "https://issuer.example"
            assert jwt.roleClaim() == "groups"
            assert jwt.tenantClaim() == "tenantId"
        }
    }

    // ── resolution order ────────────────────────────────────────────────────

    def "explicit tool-profile wins over the role mapping, which wins over the default"() {
        expect:
        web().withPropertyValues(THREE_KEYS as String[]).run { ctx ->
            ApiKeyToolProfileResolver resolver = ctx.getBean(ApiKeyToolProfileResolver)
            ApiKeyStore store = ctx.getBean(ApiKeyStore)

            assert resolver.effectiveProfile(store.findByKey(ADMIN_KEY).get()) == ToolProfile.FULL
            assert resolver.effectiveProfile(store.findByKey(OPS_KEY).get()) == ToolProfile.CODING
            assert resolver.effectiveProfile(store.findByKey(PLAIN_KEY).get()) == ToolProfile.MINIMAL

            assert resolver.explicitProfile(store.findByKey(PLAIN_KEY).get()).isEmpty()
        }
    }

    def "an unmapped role falls to default-tool-profile, not to role-mapping.default-profile"() {
        given:
        RoleToolProfileResolver roles = new RoleToolProfileResolver([admin: "FULL"], "CODING")
        ApiKeyToolProfileResolver resolver = new ApiKeyToolProfileResolver(roles, ToolProfile.MINIMAL)

        expect:
        resolver.effectiveProfile(new ApiKeyStore.ApiKeyIdentity("k", null, "unknown")) == ToolProfile.MINIMAL
        resolver.effectiveProfile(new ApiKeyStore.ApiKeyIdentity("k", null, "admin")) == ToolProfile.FULL
    }

    def "with no role mapping configured a key without tool-profile gets the default"() {
        expect:
        web().withPropertyValues(
                "jaiclaw.security.default-tool-profile=WEBHOOK_SAFE",
                "jaiclaw.security.api-keys[0].name=plain",
                "jaiclaw.security.api-keys[0].key=${PLAIN_KEY}",
                "jaiclaw.security.api-keys[0].role=jaiclaw.admin").run { ctx ->
            ApiKeyToolProfileResolver resolver = ctx.getBean(ApiKeyToolProfileResolver)
            ApiKeyStore.ApiKeyIdentity identity = ctx.getBean(ApiKeyStore).findByKey(PLAIN_KEY).get()
            assert resolver.effectiveProfile(identity) == ToolProfile.WEBHOOK_SAFE
            assert resolver.explicitProfile(identity).isEmpty()
        }
    }

    def "a key's profile may be narrower than the default"() {
        expect:
        web().withPropertyValues(
                "jaiclaw.security.default-tool-profile=CODING",
                "jaiclaw.security.api-keys[0].name=narrow",
                "jaiclaw.security.api-keys[0].key=${PLAIN_KEY}",
                "jaiclaw.security.api-keys[0].role=jaiclaw.user",
                "jaiclaw.security.api-keys[0].tool-profile=NONE").run { ctx ->
            ApiKeyToolProfileResolver resolver = ctx.getBean(ApiKeyToolProfileResolver)
            assert resolver.effectiveProfile(ctx.getBean(ApiKeyStore).findByKey(PLAIN_KEY).get()) == ToolProfile.NONE
        }
    }

    // ── the filter ──────────────────────────────────────────────────────────

    @Unroll
    def "the filter's authentication carries the key's profile (#mode-tenant, #keyName)"() {
        given:
        ApiKeyAuthenticationFilter filter = configuredFilter(tenantGuard)
        HttpServletRequest request = mockRequest(key, "acme")
        JaiClawAuthentication authed = null
        ToolProfile holderDuringChain = null
        chain.doFilter(_, _) >> {
            authed = SecurityContextHolder.getContext().getAuthentication() as JaiClawAuthentication
            holderDuringChain = ToolProfileHolder.get()
        }

        when:
        filter.doFilterInternal(request, Mock(HttpServletResponse), chain)

        then:
        authed.principal == keyName
        authed.toolProfile().orElse(null) == expected
        holderDuringChain == expected

        and: "the holder does not leak past the request"
        ToolProfileHolder.get() == null

        where:
        mode     | tenantGuard                                                      | key       | keyName  || expected
        "single" | new TenantGuard(TenantProperties.DEFAULT)                        | ADMIN_KEY | "admin"  || ToolProfile.FULL
        "single" | new TenantGuard(TenantProperties.DEFAULT)                        | OPS_KEY   | "ops"    || ToolProfile.CODING
        "single" | new TenantGuard(TenantProperties.DEFAULT)                        | PLAIN_KEY | "plain"  || null
        "multi"  | new TenantGuard(new TenantProperties(TenantMode.MULTI, "acme", false)) | ADMIN_KEY | "admin" || ToolProfile.FULL
        "multi"  | new TenantGuard(new TenantProperties(TenantMode.MULTI, "acme", false)) | OPS_KEY   | "ops"   || ToolProfile.CODING
        "multi"  | new TenantGuard(new TenantProperties(TenantMode.MULTI, "acme", false)) | PLAIN_KEY | "plain" || null
    }

    def "a defaulted key leaves the principal without a profile, so the gateway applies the default"() {
        given:
        ApiKeyAuthenticationFilter filter = configuredFilter(new TenantGuard(TenantProperties.DEFAULT))
        JaiClawAuthentication authed = null
        chain.doFilter(_, _) >> {
            authed = SecurityContextHolder.getContext().getAuthentication() as JaiClawAuthentication
        }

        when:
        filter.doFilterInternal(mockRequest(PLAIN_KEY, null), Mock(HttpServletResponse), chain)

        then:
        authed.toolProfile().isEmpty()
        authed.toString().contains("profile=default")
    }

    def "the legacy single key keeps the default profile even with a role mapping configured"() {
        given:
        ApiKeyProvider legacy = new ApiKeyProvider(LEGACY_KEY, tempDir.resolve("api-key").toString())
        ApiKeyAuthenticationFilter filter = new ApiKeyAuthenticationFilter(
                legacy, configuredStore(), new TenantGuard(TenantProperties.DEFAULT), true, null, "X-Tenant-Id")
        filter.setToolProfileResolver(configuredResolver())
        JaiClawAuthentication authed = null
        ToolProfile holderDuringChain = ToolProfile.FULL
        chain.doFilter(_, _) >> {
            authed = SecurityContextHolder.getContext().getAuthentication() as JaiClawAuthentication
            holderDuringChain = ToolProfileHolder.get()
        }

        when:
        filter.doFilterInternal(mockRequest(LEGACY_KEY, null), Mock(HttpServletResponse), chain)

        then:
        authed.principal == ApiKeyAuthenticationFilter.LEGACY_KEY_NAME
        authed.toolProfile().isEmpty()
        holderDuringChain == null
    }

    def "without a resolver the filter behaves as before 1.5.0 — no profile on any key"() {
        given:
        ApiKeyAuthenticationFilter filter = new ApiKeyAuthenticationFilter(
                null, configuredStore(), new TenantGuard(TenantProperties.DEFAULT), true, null, "X-Tenant-Id")
        JaiClawAuthentication authed = null
        chain.doFilter(_, _) >> {
            authed = SecurityContextHolder.getContext().getAuthentication() as JaiClawAuthentication
        }

        when:
        filter.doFilterInternal(mockRequest(ADMIN_KEY, null), Mock(HttpServletResponse), chain)

        then:
        authed.toolProfile().isEmpty()
    }

    def "the auto-configured filter is wired with the per-key resolver"() {
        expect:
        web().withPropertyValues(THREE_KEYS as String[]).run { ctx ->
            ApiKeyAuthenticationFilter filter = ctx.getBean(ApiKeyAuthenticationFilter)
            JaiClawAuthentication authed = null
            FilterChain capture = { req, res ->
                authed = SecurityContextHolder.getContext().getAuthentication() as JaiClawAuthentication
            } as FilterChain
            filter.doFilterInternal(mockRequest(ADMIN_KEY, null), Mock(HttpServletResponse), capture)
            assert authed.toolProfile().get() == ToolProfile.FULL
        }
    }

    // ── startup log and actuator ────────────────────────────────────────────

    def "startup logs one INFO line per key wider than the default, with the name and never the key"() {
        given:
        LogbackLogger logger = (LogbackLogger) LoggerFactory.getLogger(JaiClawSecurityAutoConfiguration)
        ListAppender<ILoggingEvent> appender = new ListAppender<>()
        appender.start()
        logger.addAppender(appender)

        when:
        web().withPropertyValues(THREE_KEYS as String[]).run { ctx ->
            assert ctx.startupFailure == null
        }
        List<String> lines = appender.list*.formattedMessage.findAll { it.contains("grants tool profile") }

        then:
        lines == [
                "API key 'admin' grants tool profile FULL (default MINIMAL)",
                "API key 'ops' grants tool profile CODING (default MINIMAL)",
        ]
        appender.list.every { ILoggingEvent e ->
            !e.formattedMessage.contains(ADMIN_KEY) && !e.formattedMessage.contains(OPS_KEY)
        }

        cleanup:
        logger.detachAppender(appender)
    }

    def "the actuator endpoint reports each key's effective profile and its source, never the key"() {
        expect:
        web().withPropertyValues(THREE_KEYS as String[]).run { ctx ->
            Map<String, Object> view = ctx.getBean(ApiKeyActuatorEndpoint).keys()
            List<Map<String, Object>> keys = view.keys as List<Map<String, Object>>
            assert keys*.name == ["admin", "ops", "plain"]
            assert keys*.toolProfile == ["FULL", "CODING", "MINIMAL"]
            assert keys*.toolProfileSource == ["key", "role-mapping", "default"]
            String rendered = view.toString()
            assert !rendered.contains(ADMIN_KEY)
            assert !rendered.contains(OPS_KEY)
            assert !rendered.contains(PLAIN_KEY)
        }
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private static ApiKeyStore configuredStore() {
        return new ConfigApiKeyStore([
                new ConfigApiKeyStore.ResolvedApiKey(ADMIN_KEY,
                        new ApiKeyStore.ApiKeyIdentity("admin", "acme", "jaiclaw.user", ToolProfile.FULL)),
                new ConfigApiKeyStore.ResolvedApiKey(OPS_KEY,
                        new ApiKeyStore.ApiKeyIdentity("ops", "acme", "jaiclaw.ops")),
                new ConfigApiKeyStore.ResolvedApiKey(PLAIN_KEY,
                        new ApiKeyStore.ApiKeyIdentity("plain", "acme", "jaiclaw.viewer")),
        ])
    }

    private static ApiKeyToolProfileResolver configuredResolver() {
        RoleToolProfileResolver roles = new RoleToolProfileResolver(
                ["jaiclaw.ops": "CODING", "jaiclaw.user": "MESSAGING"], "MINIMAL")
        return new ApiKeyToolProfileResolver(roles, ToolProfile.MINIMAL)
    }

    private static ApiKeyAuthenticationFilter configuredFilter(TenantGuard tenantGuard) {
        ApiKeyAuthenticationFilter filter = new ApiKeyAuthenticationFilter(
                null, configuredStore(), tenantGuard, true, null, "X-Tenant-Id")
        filter.setToolProfileResolver(configuredResolver())
        return filter
    }

    private HttpServletRequest mockRequest(String apiKey, String tenantId) {
        Mock(HttpServletRequest) {
            getRequestURI() >> "/api/chat"
            getHeader("X-API-Key") >> apiKey
            getHeader("X-Tenant-Id") >> tenantId
            getParameter("api_key") >> null
        }
    }

    /** The message of the outermost IllegalStateException this module threw. */
    private static String rootStateMessage(Throwable t) {
        Throwable cur = t
        String found = ""
        while (cur != null) {
            if (cur instanceof IllegalStateException && cur.message?.contains("jaiclaw.security")) {
                found = cur.message
            }
            if (cur.cause == cur) break
            cur = cur.cause
        }
        return found
    }
}
