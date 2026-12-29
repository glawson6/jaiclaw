package io.jaiclaw.tools.exec;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Pure Java command validator for shell and kubectl execution policies.
 * No Spring dependency — usable from any context.
 */
public final class CommandPolicy {

    private CommandPolicy() {}

    /**
     * Pattern matching shell metacharacters used for injection: ; | && || $( ` > < &
     * and newlines (a newline separates commands exactly like ';').
     */
    private static final Pattern SHELL_METACHAR_PATTERN = Pattern.compile(
            "[;|&`<>\\n\\r]|\\$\\("
    );

    /**
     * Validate a shell command against the given exec policy config.
     *
     * @return empty if allowed, or an error message if blocked
     */
    public static Optional<String> validate(String command, ExecPolicyConfig config) {
        if (command == null || command.isBlank()) {
            return Optional.of("Command must not be empty");
        }

        String trimmed = command.trim();

        // Blocked patterns are always checked (even in unrestricted mode)
        Optional<String> blockedMatch = checkBlockedPatterns(trimmed, config.blockedPatterns());
        if (blockedMatch.isPresent()) {
            return blockedMatch;
        }

        return switch (config.policy()) {
            case ExecPolicyConfig.POLICY_UNRESTRICTED -> Optional.empty();
            case ExecPolicyConfig.POLICY_ALLOWLIST -> validateAllowlist(trimmed, config.allowedCommands());
            case ExecPolicyConfig.POLICY_DENY_DANGEROUS -> validateDenyDangerous(trimmed);
            default -> Optional.of("Unknown exec policy: " + config.policy());
        };
    }

    /**
     * Validate a kubectl command against the given kubectl policy config.
     *
     * @return empty if allowed, or an error message if blocked
     */
    public static Optional<String> validateKubectl(String command, KubectlPolicyConfig config) {
        if (command == null || command.isBlank()) {
            return Optional.of("Command must not be empty");
        }

        // Parse exactly as KubectlExecTool will execute it (argv, no shell). Shell
        // syntax is refused in every mode — "kubectl get pods; curl ..." used to
        // pass the verb check and then run both commands under sh -c.
        ShellCommandTokenizer.Result parsed = ShellCommandTokenizer.tokenize(command.trim());
        if (parsed instanceof ShellCommandTokenizer.Rejected rejected) {
            return Optional.of(rejected.reason()
                    + ". kubectl_exec runs kubectl directly, without a shell — pipes, redirects, "
                    + "';', '&&' and substitutions are not supported.");
        }
        List<String> argv = ((ShellCommandTokenizer.Tokens) parsed).argv();

        // Must start with "kubectl" as its first token
        if (!"kubectl".equals(argv.get(0))) {
            return Optional.of("Command must start with 'kubectl'. Got: " + command);
        }

        // Extract the kubectl verb (first non-flag argument)
        int verbIndex = kubectlVerbIndex(argv);
        if (verbIndex < 0) {
            return Optional.of("No kubectl verb specified");
        }
        String verb = argv.get(verbIndex);

        // Check blocked verbs (always applied)
        if (config.blockedVerbs().contains(verb)) {
            return Optional.of("Kubectl verb '" + verb + "' is blocked by policy");
        }

        return switch (config.policy()) {
            case KubectlPolicyConfig.POLICY_UNRESTRICTED -> Optional.empty();
            case KubectlPolicyConfig.POLICY_READ_ONLY -> validateKubectlReadOnly(argv, verbIndex);
            case KubectlPolicyConfig.POLICY_ALLOWLIST -> validateKubectlAllowlist(verb, config.allowedVerbs());
            default -> Optional.of("Unknown kubectl policy: " + config.policy());
        };
    }

    /**
     * Extract the first whitespace-delimited token from a command string.
     * Used for token-based allowlist matching (fixes prefix bypass vulnerability).
     */
    public static String extractFirstToken(String command) {
        String trimmed = command.trim();
        int spaceIdx = trimmed.indexOf(' ');
        return spaceIdx == -1 ? trimmed : trimmed.substring(0, spaceIdx);
    }

    // --- Private helpers ---

    private static Optional<String> checkBlockedPatterns(String command, List<String> blockedPatterns) {
        if (blockedPatterns == null || blockedPatterns.isEmpty()) {
            return Optional.empty();
        }
        for (String pattern : blockedPatterns) {
            if (command.contains(pattern)) {
                return Optional.of("Command blocked by pattern: " + pattern);
            }
        }
        return Optional.empty();
    }

    private static Optional<String> validateAllowlist(String command, List<String> allowedCommands) {
        String firstToken = extractFirstToken(command);
        if (allowedCommands.contains(firstToken)) {
            return Optional.empty();
        }
        return Optional.of("Command '" + firstToken + "' is not in the allowed list. "
                + "Allowed: " + String.join(", ", allowedCommands));
    }

    private static Optional<String> validateDenyDangerous(String command) {
        if (SHELL_METACHAR_PATTERN.matcher(command).find()) {
            return Optional.of("Command contains blocked shell metacharacters. "
                    + "Piping, chaining, and redirection are not allowed in deny-dangerous mode.");
        }
        return Optional.empty();
    }

    /** Index of the kubectl verb in {@code argv} (first non-flag after "kubectl"), or -1. */
    private static int kubectlVerbIndex(List<String> argv) {
        // Skip flags before verb (e.g., "kubectl --context=foo get pods")
        // Handles: --flag=value, --flag value, -f value, -f=value
        boolean skipNext = false;
        for (int i = 1; i < argv.size(); i++) {
            String token = argv.get(i);
            if (skipNext) {
                skipNext = false;
                continue;
            }
            if (token.startsWith("--")) {
                // Long flag: skip next token only if no '=' (e.g., "--namespace foo")
                if (!token.contains("=")) {
                    skipNext = true;
                }
            } else if (token.startsWith("-")) {
                // Short flag: "-n kube-system" — skip next token as the flag value
                if (token.length() <= 2) {
                    skipNext = true;
                }
                // Flags like "-nkube-system" (value attached) — no skip needed
            } else {
                return i;
            }
        }
        return -1;
    }

    private static Optional<String> validateKubectlReadOnly(List<String> argv, int verbIndex) {
        String verb = argv.get(verbIndex);
        if (!KubectlPolicyConfig.READ_ONLY_VERBS.contains(verb)) {
            return Optional.of("Kubectl verb '" + verb + "' is not allowed in read-only mode. "
                    + "Allowed: " + String.join(", ", KubectlPolicyConfig.READ_ONLY_VERBS)
                    + " (config: " + String.join(", ", KubectlPolicyConfig.READ_ONLY_CONFIG_SUBCOMMANDS)
                    + "). Set jaiclaw.tools.exec.kubectl.policy=unrestricted (or allowlist) to permit more.");
        }
        if ("config".equals(verb)) {
            String sub = verbIndex + 1 < argv.size() ? argv.get(verbIndex + 1) : null;
            if (sub == null || !KubectlPolicyConfig.READ_ONLY_CONFIG_SUBCOMMANDS.contains(sub)) {
                return Optional.of("'kubectl config " + (sub == null ? "" : sub)
                        + "' is not allowed in read-only mode. Allowed: config "
                        + String.join(", config ", KubectlPolicyConfig.READ_ONLY_CONFIG_SUBCOMMANDS));
            }
        }
        // Credentials stay out of the model's context: --raw/--flatten print the
        // kubeconfig's tokens and client keys.
        for (String arg : argv) {
            if (arg.equals("--raw") || arg.startsWith("--raw=") || arg.equals("--flatten")
                    || arg.startsWith("--flatten=")) {
                if ("config".equals(verb)) {
                    return Optional.of("'" + arg + "' is not allowed with kubectl config in read-only mode "
                            + "(it would print credentials)");
                }
            }
        }
        return Optional.empty();
    }

    private static Optional<String> validateKubectlAllowlist(String verb, List<String> allowedVerbs) {
        if (allowedVerbs.contains(verb)) {
            return Optional.empty();
        }
        return Optional.of("Kubectl verb '" + verb + "' is not in the allowed list. "
                + "Allowed: " + String.join(", ", allowedVerbs));
    }
}
