package io.jaiclaw.tools.exec;

import java.util.List;

/**
 * Configuration for the shell execution policy. Pure Java — no Spring dependency.
 *
 * @param policy           "deny-dangerous" (default), "allowlist", or "unrestricted"
 * @param allowedCommands  commands allowed when policy is "allowlist" (matched by first token)
 * @param blockedPatterns  substrings always blocked (even in unrestricted mode)
 * @param maxTimeout       ceiling in seconds for command execution (default 300)
 * @param allowShellSyntax when {@code false} (default since 1.5.0) {@code shell_exec} splits the
 *                         command into an argument list and executes it directly, without a
 *                         shell; pipes, redirects, command chaining, substitution, variable
 *                         expansion and globbing are refused. When {@code true} the command
 *                         runs through {@code sh -c} as it did through 1.4.x. Bound from
 *                         {@code jaiclaw.tools.exec.allow-shell-syntax}.
 */
public record ExecPolicyConfig(
        String policy,
        List<String> allowedCommands,
        List<String> blockedPatterns,
        int maxTimeout,
        boolean allowShellSyntax
) {
    public ExecPolicyConfig {
        if (policy == null || policy.isBlank()) policy = POLICY_DENY_DANGEROUS;
        if (allowedCommands == null) allowedCommands = List.of();
        if (blockedPatterns == null) blockedPatterns = List.of();
        if (maxTimeout <= 0) maxTimeout = DEFAULT_MAX_TIMEOUT;
    }

    /**
     * Pre-1.5.0 shape. Shell syntax stays disabled — direct (argv) execution.
     */
    public ExecPolicyConfig(String policy, List<String> allowedCommands,
                            List<String> blockedPatterns, int maxTimeout) {
        this(policy, allowedCommands, blockedPatterns, maxTimeout, false);
    }

    /** A copy with {@link #allowShellSyntax()} set to the given value. */
    public ExecPolicyConfig withAllowShellSyntax(boolean value) {
        return new ExecPolicyConfig(policy, allowedCommands, blockedPatterns, maxTimeout, value);
    }

    public static final String POLICY_UNRESTRICTED = "unrestricted";
    public static final String POLICY_ALLOWLIST = "allowlist";
    public static final String POLICY_DENY_DANGEROUS = "deny-dangerous";

    public static final int DEFAULT_MAX_TIMEOUT = 300;

    public static final List<String> DEFAULT_BLOCKED_PATTERNS = List.of(
            "rm -rf /", "mkfs", "> /dev/sd"
    );

    public static final ExecPolicyConfig DEFAULT = new ExecPolicyConfig(
            POLICY_DENY_DANGEROUS, List.of(), DEFAULT_BLOCKED_PATTERNS, DEFAULT_MAX_TIMEOUT, false
    );
}
