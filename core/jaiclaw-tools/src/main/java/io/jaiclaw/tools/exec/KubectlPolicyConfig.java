package io.jaiclaw.tools.exec;

import java.util.List;

/**
 * Configuration for the kubectl execution policy. Pure Java — no Spring dependency.
 *
 * @param policy       "read-only" (default since 1.5.0), "allowlist", or "unrestricted"
 *                     (the 1.4.x default — now an explicit opt-in). A null or blank value
 *                     means "read-only".
 * @param allowedVerbs verbs allowed when policy is "allowlist"
 * @param blockedVerbs verbs always blocked (even in unrestricted mode)
 */
public record KubectlPolicyConfig(
        String policy,
        List<String> allowedVerbs,
        List<String> blockedVerbs
) {
    public KubectlPolicyConfig {
        if (policy == null || policy.isBlank()) policy = POLICY_READ_ONLY;
        if (allowedVerbs == null) allowedVerbs = List.of();
        if (blockedVerbs == null) blockedVerbs = List.of();
    }

    public static final String POLICY_UNRESTRICTED = "unrestricted";
    public static final String POLICY_READ_ONLY = "read-only";
    public static final String POLICY_ALLOWLIST = "allowlist";

    /** Read-only verbs permitted when policy is "read-only". */
    public static final List<String> READ_ONLY_VERBS = List.of(
            "get", "describe", "logs", "top", "explain", "api-resources", "api-versions",
            "version", "config"
    );

    /**
     * {@code kubectl config} subcommands permitted in read-only mode. {@code view} is
     * allowed without {@code --raw}/{@code --flatten}, which would print credentials.
     */
    public static final List<String> READ_ONLY_CONFIG_SUBCOMMANDS = List.of(
            "current-context", "get-contexts", "get-clusters", "view"
    );

    public static final KubectlPolicyConfig DEFAULT = new KubectlPolicyConfig(
            POLICY_READ_ONLY, List.of(), List.of()
    );
}
