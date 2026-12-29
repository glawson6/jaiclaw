package io.jaiclaw.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.util.List;
import java.util.Map;

/**
 * Configuration properties for JaiClaw security.
 * <p>
 * Security mode determines the authentication strategy:
 * <ul>
 *   <li>{@code api-key} (default) — auto-generated or explicit API key</li>
 *   <li>{@code jwt} — JWT token authentication</li>
 *   <li>{@code none} — no authentication (dev only, logs warning)</li>
 * </ul>
 */
@ConfigurationProperties(prefix = "jaiclaw.security")
public record JaiClawSecurityProperties(
        boolean enabled,
        String mode,
        String apiKey,
        String apiKeyFile,
        boolean timingSafeApiKey,
        JwtProperties jwt,
        RoleMappingProperties roleMapping,
        RateLimitProperties rateLimit,
        boolean allowNoneOnPublicBind,
        boolean requireHttps,
        ApiKeyFilterProperties apiKeyFilter,
        List<ApiKeyEntry> apiKeys,
        String defaultToolProfile
) {
    /**
     * The defaults the binder produces when no {@code jaiclaw.security.*} property is set.
     * For programmatic use (tests, builders); the binder never sees a factory method.
     */
    public static JaiClawSecurityProperties defaults() {
        return new JaiClawSecurityProperties();
    }

    /**
     * Deliberately {@code private}: a second public constructor on a
     * {@code @ConfigurationProperties} record lets Spring Boot 4's binder pick it
     * and silently ignore every bound value (the trap that left
     * {@code jaiclaw.security.jwt.*} and {@code role-mapping.*} unbound before
     * 1.5.0). Use {@link #defaults()}.
     */
    @SuppressWarnings("unused")
    private JaiClawSecurityProperties() {
        this(false, null, null, null, true,
                JwtProperties.defaults(), RoleMappingProperties.defaults(), RateLimitProperties.defaults(),
                false, false, ApiKeyFilterProperties.defaults(), List.of(), null);
    }

    /**
     * Backward-compatible 9-arg constructor for pre-0.9.4 callers. Defaults
     * the new {@code requireHttps} field to {@code false} (preserves dev workflow).
     *
     * <p>Deliberately {@code private}: Spring Boot 4's record binder picks a
     * public constructor by parameter-count heuristic and can silently choose
     * a delegating overload instead of the {@code @ConstructorBinding}-annotated
     * canonical constructor — nested-record fields then receive the delegate's
     * hardcoded defaults instead of yaml values. One canonical public
     * constructor per {@code @ConfigurationProperties} record is the safe
     * shape; delegating overloads must not be visible to the binder.
     */
    @SuppressWarnings("unused")
    private JaiClawSecurityProperties(
            boolean enabled, String mode, String apiKey, String apiKeyFile,
            boolean timingSafeApiKey, JwtProperties jwt, RoleMappingProperties roleMapping,
            RateLimitProperties rateLimit, boolean allowNoneOnPublicBind) {
        this(enabled, mode, apiKey, apiKeyFile, timingSafeApiKey, jwt, roleMapping,
                rateLimit, allowNoneOnPublicBind, false, ApiKeyFilterProperties.defaults(),
                List.of(), null);
    }

    /**
     * Backward-compatible 10-arg constructor for callers written against the
     * {@code requireHttps} shape (post-0.9.4, pre-{@link ApiKeyFilterProperties}).
     * Defaults the new {@code apiKeyFilter} field to its skip-list defaults
     * ({@code [/api/health, /webhook/**]}).
     *
     * <p>Deliberately {@code private} — see the sibling 9-arg constructor's
     * Javadoc above for the Boot-4 record-binder rationale.
     */
    @SuppressWarnings("unused")
    private JaiClawSecurityProperties(
            boolean enabled, String mode, String apiKey, String apiKeyFile,
            boolean timingSafeApiKey, JwtProperties jwt, RoleMappingProperties roleMapping,
            RateLimitProperties rateLimit, boolean allowNoneOnPublicBind, boolean requireHttps) {
        this(enabled, mode, apiKey, apiKeyFile, timingSafeApiKey, jwt, roleMapping,
                rateLimit, allowNoneOnPublicBind, requireHttps, ApiKeyFilterProperties.defaults(),
                List.of(), null);
    }

    /**
     * Backward-compatible 11-arg constructor for callers written before
     * {@code apiKeys} / {@code defaultToolProfile} existed. Defaults to an
     * empty key list (legacy single-key path) and the default tool profile
     * ({@link #DEFAULT_TOOL_PROFILE}).
     *
     * <p>Deliberately {@code private} — see the sibling 9-arg constructor's
     * Javadoc above for the Boot-4 record-binder rationale.
     */
    @SuppressWarnings("unused")
    private JaiClawSecurityProperties(
            boolean enabled, String mode, String apiKey, String apiKeyFile,
            boolean timingSafeApiKey, JwtProperties jwt, RoleMappingProperties roleMapping,
            RateLimitProperties rateLimit, boolean allowNoneOnPublicBind, boolean requireHttps,
            ApiKeyFilterProperties apiKeyFilter) {
        this(enabled, mode, apiKey, apiKeyFile, timingSafeApiKey, jwt, roleMapping,
                rateLimit, allowNoneOnPublicBind, requireHttps, apiKeyFilter,
                List.of(), null);
    }

    @ConstructorBinding
    public JaiClawSecurityProperties {
        // Backward compatibility: derive mode from enabled flag if mode not set explicitly.
        // Only default when mode is genuinely absent (null), not when set to an explicit value.
        if (mode == null) {
            mode = enabled ? "jwt" : "api-key";
        }
        if (apiKeyFile == null || apiKeyFile.isBlank()) {
            apiKeyFile = System.getProperty("user.home") + "/.jaiclaw/api-key";
        }
        if (jwt == null) jwt = JwtProperties.defaults();
        if (roleMapping == null) roleMapping = RoleMappingProperties.defaults();
        if (rateLimit == null) rateLimit = RateLimitProperties.defaults();
        if (apiKeyFilter == null) apiKeyFilter = ApiKeyFilterProperties.defaults();
        apiKeys = apiKeys == null ? List.of() : List.copyOf(apiKeys);
        if (defaultToolProfile == null || defaultToolProfile.isBlank()) {
            // MINIMAL since 1.5.0. 1.2.0–1.4.x defaulted to the fail-open FULL;
            // 1.3.0 retagged the read-only tools so MINIMAL is a usable working
            // set. See SECURITY.md and docs/dev/TENANT-RESOLUTION-REMEDIATION.md.
            defaultToolProfile = DEFAULT_TOOL_PROFILE;
        }
    }

    /**
     * The default tool profile applied to requests that carry no authenticated
     * profile (api-key principals without a per-key profile, {@code mode=none},
     * channel-originated messages). {@code MINIMAL} since 1.5.0 — fail-closed.
     * Replaces {@code DEFAULT_TOOL_PROFILE_1_2 = "FULL"} (1.2.0–1.4.x, fail-open).
     */
    public static final String DEFAULT_TOOL_PROFILE = "MINIMAL";

    /** The configured default profile, parsed. */
    public io.jaiclaw.core.tool.ToolProfile resolvedDefaultToolProfile() {
        return io.jaiclaw.core.tool.ToolProfile.valueOf(defaultToolProfile.toUpperCase());
    }

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private boolean enabled;
        private String mode;
        private String apiKey;
        private String apiKeyFile;
        private boolean timingSafeApiKey;
        private JwtProperties jwt;
        private RoleMappingProperties roleMapping;
        private RateLimitProperties rateLimit;
        private boolean allowNoneOnPublicBind;
        private boolean requireHttps;
        private ApiKeyFilterProperties apiKeyFilter;
        private List<ApiKeyEntry> apiKeys;
        private String defaultToolProfile;

        public Builder enabled(boolean enabled) { this.enabled = enabled; return this; }
        public Builder mode(String mode) { this.mode = mode; return this; }
        public Builder apiKey(String apiKey) { this.apiKey = apiKey; return this; }
        public Builder apiKeyFile(String apiKeyFile) { this.apiKeyFile = apiKeyFile; return this; }
        public Builder timingSafeApiKey(boolean timingSafeApiKey) { this.timingSafeApiKey = timingSafeApiKey; return this; }
        public Builder jwt(JwtProperties jwt) { this.jwt = jwt; return this; }
        public Builder roleMapping(RoleMappingProperties roleMapping) { this.roleMapping = roleMapping; return this; }
        public Builder rateLimit(RateLimitProperties rateLimit) { this.rateLimit = rateLimit; return this; }
        public Builder allowNoneOnPublicBind(boolean v) { this.allowNoneOnPublicBind = v; return this; }
        public Builder requireHttps(boolean v) { this.requireHttps = v; return this; }
        public Builder apiKeyFilter(ApiKeyFilterProperties apiKeyFilter) { this.apiKeyFilter = apiKeyFilter; return this; }
        public Builder apiKeys(List<ApiKeyEntry> apiKeys) { this.apiKeys = apiKeys; return this; }
        public Builder defaultToolProfile(String defaultToolProfile) { this.defaultToolProfile = defaultToolProfile; return this; }

        public JaiClawSecurityProperties build() {
            return new JaiClawSecurityProperties(enabled, mode, apiKey, apiKeyFile, timingSafeApiKey,
                    jwt, roleMapping, rateLimit, allowNoneOnPublicBind, requireHttps, apiKeyFilter,
                    apiKeys, defaultToolProfile);
        }
    }

    public record JwtProperties(
            String secret,
            String issuer,
            String tenantClaim,
            String roleClaim
    ) {
        /**
         * No-arg default. Deliberately {@code private} — a second public
         * constructor lets Spring Boot 4's record binder pick it over the
         * canonical one, which silently drops every {@code jaiclaw.security.jwt.*}
         * value. Use {@link #defaults()} for programmatic defaults.
         */
        @SuppressWarnings("unused")
        private JwtProperties() {
            this(null, null, "tenantId", "roles");
        }

        public JwtProperties {
            if (tenantClaim == null || tenantClaim.isBlank()) tenantClaim = "tenantId";
            if (roleClaim == null || roleClaim.isBlank()) roleClaim = "roles";
        }

        /** Programmatic default instance — no secret, claims {@code tenantId} / {@code roles}. */
        public static JwtProperties defaults() {
            return new JwtProperties(null, null, "tenantId", "roles");
        }
    }

    /**
     * Role → {@link io.jaiclaw.core.tool.ToolProfile} mapping, property path
     * {@code jaiclaw.security.role-mapping.*}. Read by JWT mode for token roles
     * and, since 1.5.0, by api-key mode for each key's {@code role} (SEV-065).
     */
    public record RoleMappingProperties(
            Map<String, String> roleToProfile,
            String defaultProfile
    ) {
        /**
         * No-arg default. Deliberately {@code private}: through 1.5.0-SNAPSHOT
         * this was public, and Spring Boot 4's record binder chose it over the
         * canonical constructor — so {@code jaiclaw.security.role-mapping.*}
         * never bound and every role mapped to nothing. Use {@link #defaults()}.
         */
        @SuppressWarnings("unused")
        private RoleMappingProperties() {
            this(Map.of(), "MINIMAL");
        }

        /** Programmatic default instance — no mappings, default profile {@code MINIMAL}. */
        public static RoleMappingProperties defaults() {
            return new RoleMappingProperties(Map.of(), "MINIMAL");
        }

        public RoleMappingProperties {
            if (roleToProfile == null) roleToProfile = Map.of();
            if (defaultProfile == null || defaultProfile.isBlank()) defaultProfile = "MINIMAL";
        }
    }

    public record RateLimitProperties(
            boolean enabled,
            int maxRequestsPerWindow,
            int windowSeconds,
            int cleanupIntervalSeconds,
            List<String> skipPaths
    ) {
        /**
         * No-arg default. Deliberately {@code private} — see the outer
         * {@link JaiClawSecurityProperties} 9-arg constructor's Javadoc for
         * why any additional public constructor beyond the canonical form
         * causes Spring Boot 4's record binder to silently drop yaml values
         * for this nested record. Use {@link #defaults()} for programmatic
         * defaults.
         */
        @SuppressWarnings("unused")
        private RateLimitProperties() {
            this(false, 60, 60, 300, List.of());
        }

        /** Programmatic default instance — disabled, standard limits, empty skip list. */
        public static RateLimitProperties defaults() {
            return new RateLimitProperties(false, 60, 60, 300, List.of());
        }

        /**
         * Backward-compatible 4-arg constructor for callers written before
         * {@link #skipPaths} was added. Defaults the new field to an empty
         * list (the existing {@code /api/**} whitelist gate in
         * {@link RateLimitFilter#shouldNotFilter} is the primary exclusion).
         *
         * <p>Deliberately {@code private} — see the outer
         * {@link JaiClawSecurityProperties} 9-arg constructor's Javadoc for
         * why delegating overloads must not be visible to Spring Boot 4's
         * record binder.
         */
        @SuppressWarnings("unused")
        private RateLimitProperties(boolean enabled, int maxRequestsPerWindow,
                                     int windowSeconds, int cleanupIntervalSeconds) {
            this(enabled, maxRequestsPerWindow, windowSeconds, cleanupIntervalSeconds, List.of());
        }

        public RateLimitProperties {
            if (maxRequestsPerWindow <= 0) maxRequestsPerWindow = 60;
            if (windowSeconds <= 0) windowSeconds = 60;
            if (cleanupIntervalSeconds <= 0) cleanupIntervalSeconds = 300;
            if (skipPaths == null) skipPaths = List.of();
            else skipPaths = List.copyOf(skipPaths);
        }

        public static Builder builder() { return new Builder(); }

        public static final class Builder {
            private boolean enabled;
            private int maxRequestsPerWindow;
            private int windowSeconds;
            private int cleanupIntervalSeconds;
            private List<String> skipPaths;

            public Builder enabled(boolean enabled) { this.enabled = enabled; return this; }
            public Builder maxRequestsPerWindow(int maxRequestsPerWindow) { this.maxRequestsPerWindow = maxRequestsPerWindow; return this; }
            public Builder windowSeconds(int windowSeconds) { this.windowSeconds = windowSeconds; return this; }
            public Builder cleanupIntervalSeconds(int cleanupIntervalSeconds) { this.cleanupIntervalSeconds = cleanupIntervalSeconds; return this; }
            public Builder skipPaths(List<String> skipPaths) { this.skipPaths = skipPaths; return this; }

            public RateLimitProperties build() {
                return new RateLimitProperties(enabled, maxRequestsPerWindow, windowSeconds,
                        cleanupIntervalSeconds, skipPaths);
            }
        }
    }

    /**
     * Configuration for {@link ApiKeyAuthenticationFilter}. Property path
     * {@code jaiclaw.security.api-key-filter.*}. Named to avoid a collision
     * with the existing top-level {@code apiKey} scalar
     * ({@code jaiclaw.security.api-key=<secret>}).
     *
     * @param skipPaths request paths that bypass the API-key check entirely.
     *                  Each entry is a Spring {@code PathPattern} —
     *                  {@code **} for prefix wildcards, {@code *} for a
     *                  single segment. Defaults to {@code [/api/health,
     *                  /webhook/**]} to preserve the pre-configurable
     *                  hard-coded behavior.
     */
    public record ApiKeyFilterProperties(
            List<String> skipPaths
    ) {
        /**
         * No-arg default. Deliberately {@code private} — see the outer
         * {@link JaiClawSecurityProperties} 9-arg constructor's Javadoc for
         * why any additional public constructor beyond the canonical form
         * causes Spring Boot 4's record binder to silently drop yaml values
         * for this nested record. Use {@link #defaults()} for programmatic
         * defaults.
         */
        @SuppressWarnings("unused")
        private ApiKeyFilterProperties() {
            this(null);
        }

        /** Programmatic default instance — {@code [/api/health, /webhook/**]}. */
        public static ApiKeyFilterProperties defaults() {
            return new ApiKeyFilterProperties(List.of());
        }

        public ApiKeyFilterProperties {
            if (skipPaths == null || skipPaths.isEmpty()) {
                skipPaths = List.of("/api/health", "/webhook/**",
                        "/.well-known/oauth-protected-resource",
                        "/api/identity/link/callback");
            } else {
                skipPaths = List.copyOf(skipPaths);
            }
        }

        public static Builder builder() { return new Builder(); }

        public static final class Builder {
            private List<String> skipPaths;

            public Builder skipPaths(List<String> skipPaths) { this.skipPaths = skipPaths; return this; }

            public ApiKeyFilterProperties build() {
                return new ApiKeyFilterProperties(skipPaths);
            }
        }
    }
}
