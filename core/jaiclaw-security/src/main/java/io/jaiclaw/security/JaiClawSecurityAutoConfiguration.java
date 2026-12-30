package io.jaiclaw.security;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;

import io.jaiclaw.core.tenant.AuthenticatedTenantSupplier;
import io.jaiclaw.security.authn.SecurityContextAuthenticatedTenantSupplier;
import io.jaiclaw.core.secrets.SecretReference;
import io.jaiclaw.core.secrets.SecretResolution;
import io.jaiclaw.core.secrets.SecretsResolver;
import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.core.tenant.TenantProperties;
import io.jaiclaw.core.tool.ToolProfile;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Auto-configuration for JaiClaw security. Three modes:
 * <ul>
 *   <li>{@code api-key} (default) — auto-generated or explicit API key authentication</li>
 *   <li>{@code jwt} — JWT token authentication with role-based tool filtering</li>
 *   <li>{@code none} — permissive, no authentication (local demos only; refused
 *       when {@code jaiclaw.security.production=true})</li>
 * </ul>
 *
 * <p>Since 2.0.0 {@code jaiclaw-spring-boot-starter} depends on this module
 * unconditionally, so every servlet web application built on the starter is
 * protected by api-key authentication unless it opts into another mode. The
 * configuration is limited to servlet web applications — it installs servlet
 * filters — so non-web apps (the shell, the CLI, batch pipelines) are unaffected.
 * The FIPS posture check, which is not web-specific, lives in
 * {@link JaiClawSecurityPostureAutoConfiguration}.
 */
@AutoConfiguration
@ConditionalOnClass(name = "org.springframework.security.web.SecurityFilterChain")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(JaiClawSecurityProperties.class)
public class JaiClawSecurityAutoConfiguration {

    /**
     * When {@code true}, {@code jaiclaw.security.mode=none} is refused at startup
     * regardless of bind address or waiver. Default {@code false}.
     */
    public static final String PRODUCTION_PROPERTY = "jaiclaw.security.production";

    private static final Logger log = LoggerFactory.getLogger(JaiClawSecurityAutoConfiguration.class);

    /**
     * Bridges the validated security principal to the gateway's tenant
     * resolution, without the gateway having to depend on Spring Security.
     *
     * <p>Registered unconditionally so it is available in every mode: in
     * {@code none} mode it simply always answers empty.
     */
    @Bean
    @ConditionalOnMissingBean(AuthenticatedTenantSupplier.class)
    public AuthenticatedTenantSupplier authenticatedTenantSupplier() {
        return new SecurityContextAuthenticatedTenantSupplier();
    }

    /**
     * Always-active logger that reports the security mode at startup.
     */
    @Bean
    @ConditionalOnMissingBean(SecurityModeLogger.class)
    public SecurityModeLogger securityModeLogger(JaiClawSecurityProperties properties,
                                                  ObjectProvider<ApiKeyProvider> apiKeyProvider) {
        return new SecurityModeLogger(properties, apiKeyProvider.getIfAvailable());
    }

    /**
     * T1-7: enforce HTTPS on non-loopback binds when
     * {@code jaiclaw.security.require-https=true}. Bean creation is the
     * enforcement point — throwing here aborts Spring startup before any
     * traffic hits the wire.
     */
    @Bean
    public RequireHttpsStartupGuard requireHttpsStartupGuard(
            org.springframework.core.env.Environment env,
            JaiClawSecurityProperties properties) {
        RequireHttpsStartupGuard guard = new RequireHttpsStartupGuard(env, properties);
        guard.enforce();
        return guard;
    }

    /**
     * Rate limit filter — shared across API key and JWT modes.
     */
    @Bean
    @ConditionalOnProperty(name = "jaiclaw.security.rate-limit.enabled", havingValue = "true")
    @ConditionalOnMissingBean(RateLimitFilter.class)
    RateLimitFilter rateLimitFilter(JaiClawSecurityProperties properties) {
        JaiClawSecurityProperties.RateLimitProperties rl = properties.rateLimit();
        return new RateLimitFilter(rl.maxRequestsPerWindow(), rl.windowSeconds(),
                rl.cleanupIntervalSeconds(), rl.skipPaths());
    }

    /**
     * Applies standard security response headers to all filter chains.
     */
    private static void configureSecurityHeaders(HttpSecurity http) throws Exception {
        http.headers(headers -> headers
                .contentTypeOptions(Customizer.withDefaults())
                .frameOptions(frame -> frame.deny())
                .referrerPolicy(ref -> ref.policy(
                        ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                .httpStrictTransportSecurity(hsts -> hsts
                        .includeSubDomains(true)
                        .maxAgeInSeconds(31536000))
        );
    }

    // ── API Key mode (default) ──────────────────────────────────────────────

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "jaiclaw.security.mode", havingValue = "api-key", matchIfMissing = true)
    @EnableWebSecurity
    @EnableMethodSecurity
    static class ApiKeySecurityConfiguration {

        @Bean
        @ConditionalOnMissingBean(ApiKeyProvider.class)
        ApiKeyProvider apiKeyProvider(JaiClawSecurityProperties properties) {
            return new ApiKeyProvider(properties.apiKey(), properties.apiKeyFile());
        }

        /**
         * Multi-key store from {@code jaiclaw.security.api-keys[]}.
         *
         * <p>Key material is resolved here, once at startup: literal values are
         * taken as-is (Spring has already expanded any {@code ${ENV_VAR}}
         * placeholder) and {@code secret-ref} entries are dereferenced through
         * the core {@link SecretsResolver} when one is present.
         */
        /**
         * Role → profile mapping from {@code jaiclaw.security.role-mapping.*} —
         * the same mapping, and the same resolver type, JWT mode uses. In
         * api-key mode it maps each key's {@code role} when the key sets no
         * {@code tool-profile} of its own.
         */
        @Bean
        @ConditionalOnMissingBean(RoleToolProfileResolver.class)
        RoleToolProfileResolver roleToolProfileResolver(JaiClawSecurityProperties properties) {
            JaiClawSecurityProperties.RoleMappingProperties mapping = properties.roleMapping();
            return new RoleToolProfileResolver(mapping.roleToProfile(), mapping.defaultProfile());
        }

        /**
         * Per-key tool profile resolution (SEV-065): the key's
         * {@code tool-profile}, else its role through the role mapping, else
         * {@code jaiclaw.security.default-tool-profile}.
         */
        @Bean
        @ConditionalOnMissingBean(ApiKeyToolProfileResolver.class)
        ApiKeyToolProfileResolver apiKeyToolProfileResolver(
                JaiClawSecurityProperties properties,
                ObjectProvider<RoleToolProfileResolver> roleResolver) {
            ToolProfile defaultProfile;
            try {
                defaultProfile = properties.resolvedDefaultToolProfile();
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException(
                        "Invalid jaiclaw.security.default-tool-profile='"
                                + properties.defaultToolProfile() + "'. Valid values: "
                                + java.util.Arrays.toString(ToolProfile.values()) + ".", e);
            }
            return new ApiKeyToolProfileResolver(roleResolver.getIfAvailable(), defaultProfile);
        }

        @Bean
        @ConditionalOnMissingBean(ApiKeyStore.class)
        ApiKeyStore apiKeyStore(JaiClawSecurityProperties properties,
                                ObjectProvider<SecretsResolver> secretsResolver,
                                ObjectProvider<TenantGuard> tenantGuard,
                                ApiKeyToolProfileResolver toolProfileResolver) {
            List<ConfigApiKeyStore.ResolvedApiKey> resolved = new ArrayList<>();
            boolean multiTenant = tenantGuard.getIfAvailable(
                    () -> new TenantGuard(TenantProperties.DEFAULT)).isMultiTenant();

            for (ApiKeyEntry entry : properties.apiKeys()) {
                // Fail fast and loudly: a key that cannot authenticate anyone is a
                // configuration error, and discovering it as a 401 in production is
                // strictly worse than discovering it at startup.
                if (entry.role() == null) {
                    throw new IllegalStateException(
                            "jaiclaw.security.api-keys entry '" + entry.name()
                                    + "' has no 'role'. Every API key must declare exactly one "
                                    + "role — a key with no role would authenticate with no "
                                    + "authority, which is never what was intended.");
                }
                if (!entry.hasKeyMaterial()) {
                    throw new IllegalStateException(
                            "jaiclaw.security.api-keys entry '" + entry.name()
                                    + "' has neither 'key' nor 'secret-ref'.");
                }

                String material = resolveKeyMaterial(entry, secretsResolver.getIfAvailable());
                if (material == null || material.isBlank()) {
                    throw new IllegalStateException(
                            "jaiclaw.security.api-keys entry '" + entry.name()
                                    + "' resolved to empty key material.");
                }

                if (multiTenant && entry.tenantId() == null) {
                    log.warn("API key '{}' declares no tenant-id. In multi-tenant mode it can "
                            + "never authenticate — every request will be rejected.", entry.name());
                }

                ToolProfile keyProfile = parseKeyToolProfile(entry);
                ApiKeyStore.ApiKeyIdentity identity = new ApiKeyStore.ApiKeyIdentity(
                        entry.name(), entry.tenantId(), entry.role(), keyProfile);
                logWiderThanDefault(identity, toolProfileResolver);

                resolved.add(new ConfigApiKeyStore.ResolvedApiKey(material, identity));
            }

            if (multiTenant && resolved.isEmpty() && properties.apiKey() == null) {
                log.warn("jaiclaw.tenant.mode=multi with no jaiclaw.security.api-keys[] configured. "
                        + "The legacy single key has no tenant association, so every multi-tenant "
                        + "request will be rejected with 401. Configure api-keys[] with a "
                        + "tenant-id and role per key.");
            }

            log.info("API key store initialized with {} configured key(s)", resolved.size());
            return new ConfigApiKeyStore(resolved);
        }

        /**
         * Parse an entry's {@code tool-profile}, failing startup on an unknown
         * name. A typo here must not silently degrade to the default — the
         * operator would believe the key was scoped when it was not, or that it
         * could do what it cannot.
         */
        private static ToolProfile parseKeyToolProfile(ApiKeyEntry entry) {
            try {
                return entry.parsedToolProfile();
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException(
                        "jaiclaw.security.api-keys entry '" + entry.name()
                                + "' has an invalid tool-profile '" + entry.toolProfile()
                                + "'. Valid values (case-insensitive): "
                                + java.util.Arrays.toString(ToolProfile.values()) + ".", e);
            }
        }

        /**
         * One INFO line per key whose profile is wider than the deployment
         * default — the keys an operator reviewing access most needs to see.
         * Logs the key's name only, never key material.
         */
        private static void logWiderThanDefault(ApiKeyStore.ApiKeyIdentity identity,
                                                ApiKeyToolProfileResolver toolProfileResolver) {
            ToolProfile effective = toolProfileResolver.effectiveProfile(identity);
            ToolProfile defaultProfile = toolProfileResolver.defaultProfile();
            if (effective.privilege() > defaultProfile.privilege()) {
                log.info("API key '{}' grants tool profile {} (default {})",
                        identity.keyName(), effective, defaultProfile);
            }
        }

        private static String resolveKeyMaterial(ApiKeyEntry entry, SecretsResolver resolver) {
            if (entry.secretRef() == null) {
                return entry.key();
            }
            if (resolver == null) {
                throw new IllegalStateException(
                        "jaiclaw.security.api-keys entry '" + entry.name()
                                + "' uses secret-ref='" + entry.secretRef()
                                + "' but no SecretsResolver bean is present. Add a secrets "
                                + "provider or supply the key inline.");
            }
            SecretReference ref = SecretReference.parse(entry.secretRef());
            SecretResolution resolution = resolver.resolve(ref.item());
            if (resolution instanceof SecretResolution.Resolved r) {
                return r.value();
            }
            throw new IllegalStateException(
                    "jaiclaw.security.api-keys entry '" + entry.name()
                            + "' could not resolve secret-ref='" + entry.secretRef() + "'");
        }

        @Bean
        @ConditionalOnMissingBean(ApiKeyAuthenticationFilter.class)
        ApiKeyAuthenticationFilter apiKeyAuthenticationFilter(
                ApiKeyProvider apiKeyProvider,
                ApiKeyStore apiKeyStore,
                JaiClawSecurityProperties properties,
                ObjectProvider<TenantGuard> tenantGuard,
                ApiKeyToolProfileResolver toolProfileResolver,
                Environment environment) {
            // Pre-1.2.0 this passed null for tenantGuard, which left the entire
            // multi-tenant branch of the filter as dead code — nothing ever
            // established a tenant in api-key mode.
            ApiKeyAuthenticationFilter filter = new ApiKeyAuthenticationFilter(
                    apiKeyProvider,
                    apiKeyStore,
                    tenantGuard.getIfAvailable(() -> new TenantGuard(TenantProperties.DEFAULT)),
                    properties.timingSafeApiKey(),
                    properties.apiKeyFilter().skipPaths(),
                    environment.getProperty("jaiclaw.tenant.tenant-header", "X-Tenant-Id"));
            // Before 2.0.0 (SEV-065) every key fell back to the global default,
            // so one key needing FULL forced FULL on every caller.
            filter.setToolProfileResolver(toolProfileResolver);
            return filter;
        }

        @Bean
        @ConditionalOnMissingBean(SecurityFilterChain.class)
        SecurityFilterChain apiKeyFilterChain(HttpSecurity http,
                                              ApiKeyAuthenticationFilter apiKeyFilter,
                                              ObjectProvider<RateLimitFilter> rateLimitFilterProvider)
                throws Exception {
            configureSecurityHeaders(http);
            HttpSecurity builder = http
                    .csrf(AbstractHttpConfigurer::disable)
                    .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                    .authorizeHttpRequests(auth -> auth
                            .requestMatchers("/api/health").permitAll()
                            // RFC 9728 discovery. Must be reachable unauthenticated —
                            // a client cannot authenticate until it has read it.
                            .requestMatchers("/.well-known/oauth-protected-resource").permitAll()
                            // OAuth redirect target for channel linking. Reached by the
                            // user's browser before they have any credential — the
                            // single-use OAuth state is what makes it safe.
                            .requestMatchers("/api/identity/link/callback").permitAll()
                            .requestMatchers("/webhook/**").permitAll()
                            .requestMatchers("/api/**").authenticated()
                            .requestMatchers("/mcp/**").authenticated()
                            .anyRequest().denyAll()
                    )
                    .addFilterBefore(apiKeyFilter, UsernamePasswordAuthenticationFilter.class);

            RateLimitFilter rateLimitFilter = rateLimitFilterProvider.getIfAvailable();
            if (rateLimitFilter != null) {
                builder.addFilterAfter(rateLimitFilter, ApiKeyAuthenticationFilter.class);
            }

            return builder.build();
        }
    }

    // ── JWT mode ────────────────────────────────────────────────────────────

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "jaiclaw.security.mode", havingValue = "jwt")
    @EnableWebSecurity
    @EnableMethodSecurity
    static class JwtSecurityConfiguration {

        @Bean
        @ConditionalOnMissingBean(JwtTokenValidator.class)
        JwtTokenValidator jwtTokenValidator(JaiClawSecurityProperties properties) {
            JaiClawSecurityProperties.JwtProperties jwt = properties.jwt();
            if (jwt.secret() == null || jwt.secret().isBlank()) {
                throw new IllegalStateException(
                        "jaiclaw.security.jwt.secret must be set when jaiclaw.security.mode=jwt");
            }
            if (jwt.secret().length() < 32) {
                throw new IllegalStateException(
                        "jaiclaw.security.jwt.secret must be at least 32 characters (256 bits) for HMAC-SHA256. "
                                + "Current length: " + jwt.secret().length());
            }
            return new JwtTokenValidator(jwt.secret(), jwt.issuer(),
                    jwt.tenantClaim(), jwt.roleClaim());
        }

        @Bean
        @ConditionalOnMissingBean(RoleToolProfileResolver.class)
        RoleToolProfileResolver roleToolProfileResolver(JaiClawSecurityProperties properties) {
            JaiClawSecurityProperties.RoleMappingProperties mapping = properties.roleMapping();
            return new RoleToolProfileResolver(mapping.roleToProfile(), mapping.defaultProfile());
        }

        @Bean
        @ConditionalOnMissingBean(JwtAuthenticationFilter.class)
        JwtAuthenticationFilter jwtAuthenticationFilter(
                JwtTokenValidator validator,
                ObjectProvider<RoleToolProfileResolver> resolverProvider) {
            return new JwtAuthenticationFilter(validator, resolverProvider.getIfAvailable());
        }

        @Bean
        @ConditionalOnMissingBean(SecurityFilterChain.class)
        SecurityFilterChain jwtFilterChain(HttpSecurity http,
                                           JwtAuthenticationFilter jwtFilter,
                                           ObjectProvider<RateLimitFilter> rateLimitFilterProvider)
                throws Exception {
            configureSecurityHeaders(http);
            HttpSecurity builder = http
                    .csrf(AbstractHttpConfigurer::disable)
                    .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                    .authorizeHttpRequests(auth -> auth
                            .requestMatchers("/api/health").permitAll()
                            // RFC 9728 discovery. Must be reachable unauthenticated —
                            // a client cannot authenticate until it has read it.
                            .requestMatchers("/.well-known/oauth-protected-resource").permitAll()
                            // OAuth redirect target for channel linking. Reached by the
                            // user's browser before they have any credential — the
                            // single-use OAuth state is what makes it safe.
                            .requestMatchers("/api/identity/link/callback").permitAll()
                            .requestMatchers("/webhook/**").permitAll()
                            .requestMatchers("/api/**").authenticated()
                            .requestMatchers("/mcp/**").authenticated()
                            .anyRequest().denyAll()
                    )
                    .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);

            RateLimitFilter rateLimitFilter = rateLimitFilterProvider.getIfAvailable();
            if (rateLimitFilter != null) {
                builder.addFilterAfter(rateLimitFilter, JwtAuthenticationFilter.class);
            }

            return builder.build();
        }
    }

    // ── None mode (permissive) ──────────────────────────────────────────────

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "jaiclaw.security.mode", havingValue = "none")
    @EnableWebSecurity
    @EnableMethodSecurity
    static class NoneSecurityConfiguration {

        private static final Logger log = LoggerFactory.getLogger(NoneSecurityConfiguration.class);

        /**
         * Loopback bind addresses. {@code mode=none} is permitted on
         * any of these without the waiver flag because traffic is
         * already constrained to the local machine.
         *
         * <p>Empty string is included because Spring Boot's default
         * {@code server.address} is empty, which binds to all
         * interfaces. We treat that as public — it is, on multi-NIC
         * machines and containers — and require the waiver.
         */
        private static final Set<String> LOOPBACK_BINDS = Set.of(
                "127.0.0.1", "localhost", "::1", "0:0:0:0:0:0:0:1");

        private final Environment env;
        private final JaiClawSecurityProperties props;

        NoneSecurityConfiguration(Environment env, JaiClawSecurityProperties props) {
            this.env = env;
            this.props = props;
        }

        /**
         * Fail-fast guard: {@code mode=none} on a non-localhost bind
         * is almost always an operator footgun. We refuse to start
         * unless {@code jaiclaw.security.allow-none-on-public-bind=true}
         * is explicitly set as a waiver.
         *
         * <p>Added in 0.9.2 — see docs/dev/RELEASE-PLAN-0.9.2.md §5.
         */
        @PostConstruct
        void verifyBindAddress() {
            // 2.0.0: an explicit production flag refuses mode=none outright —
            // no bind address or waiver makes an unauthenticated production
            // deployment acceptable.
            if (env.getProperty(PRODUCTION_PROPERTY, Boolean.class, false)) {
                throw new IllegalStateException(
                        "Refusing to start: jaiclaw.security.mode=none while "
                                + PRODUCTION_PROPERTY + "=true. mode=none disables all "
                                + "authentication and is for local demos only. Set "
                                + "jaiclaw.security.mode=api-key (default), jwt or oidc, or remove "
                                + PRODUCTION_PROPERTY + " for a non-production run.");
            }
            String bind = env.getProperty("server.address", "").trim();
            if (LOOPBACK_BINDS.contains(bind)) {
                log.info("jaiclaw.security.mode=none on loopback bind '{}' — no auth, no guard required",
                        bind.isEmpty() ? "127.0.0.1" : bind);
                return;
            }
            if (props.allowNoneOnPublicBind()) {
                log.warn("jaiclaw.security.mode=none on non-loopback bind '{}' — running unauthenticated "
                        + "because jaiclaw.security.allow-none-on-public-bind=true. THIS IS DANGEROUS.",
                        bind.isEmpty() ? "all interfaces" : bind);
                return;
            }
            throw new IllegalStateException(
                    "Refusing to start: jaiclaw.security.mode=none on bind '"
                            + (bind.isEmpty() ? "all interfaces (default)" : bind) + "'. "
                            + "Unauthenticated access on a non-loopback bind is almost certainly a "
                            + "configuration error. Either:\n"
                            + "  - Set jaiclaw.security.mode=api-key (or jwt) for production, OR\n"
                            + "  - Set server.address=127.0.0.1 to constrain to localhost, OR\n"
                            + "  - If you really mean it, set "
                            + "jaiclaw.security.allow-none-on-public-bind=true.");
        }

        @Bean
        @ConditionalOnMissingBean(SecurityFilterChain.class)
        SecurityFilterChain permissiveFilterChain(HttpSecurity http) throws Exception {
            configureSecurityHeaders(http);
            return http
                    .csrf(AbstractHttpConfigurer::disable)
                    .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                    .build();
        }
    }
}
