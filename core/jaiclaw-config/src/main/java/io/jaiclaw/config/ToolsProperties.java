package io.jaiclaw.config;

import java.util.List;
import java.util.Map;
import java.util.Set;

public record ToolsProperties(
        String profile,
        Set<String> allow,
        Set<String> deny,
        Map<String, CompositeProfileEntry> compositeProfiles,
        WebToolsProperties web,
        ExecToolProperties exec,
        CodeToolsProperties code
) {
    public static final ToolsProperties DEFAULT = new ToolsProperties(
            "coding", Set.of(), Set.of(), Map.of(),
            WebToolsProperties.DEFAULT, ExecToolProperties.DEFAULT, CodeToolsProperties.DEFAULT
    );

    public ToolsProperties {
        if (compositeProfiles == null) compositeProfiles = Map.of();
        if (web == null) web = WebToolsProperties.DEFAULT;
        if (exec == null) exec = ExecToolProperties.DEFAULT;
        if (code == null) code = CodeToolsProperties.DEFAULT;
    }

    /**
     * YAML-bound entry for a composite tool profile definition.
     */
    public record CompositeProfileEntry(
            List<String> profiles,
            List<String> allow,
            List<String> deny
    ) {
        public CompositeProfileEntry {
            if (profiles == null) profiles = List.of();
            if (allow == null) allow = List.of();
            if (deny == null) deny = List.of();
        }
    }

    public record WebToolsProperties(
            boolean searchEnabled,
            boolean fetchEnabled,
            boolean ssrfProtection
    ) {
        public static final WebToolsProperties DEFAULT = new WebToolsProperties(true, true, true);
    }

    /**
     * {@code jaiclaw.tools.exec.*}.
     *
     * @param allowShellSyntax {@code jaiclaw.tools.exec.allow-shell-syntax} (default
     *                         {@code false} since 2.0.0). When false, {@code shell_exec}
     *                         splits the command into arguments and runs the program
     *                         directly — no pipes, redirects, chaining, substitution,
     *                         expansion or globbing. When true it runs the command
     *                         through {@code sh -c} (the 1.4.x behaviour).
     */
    public record ExecToolProperties(
            String host,
            String policy,
            List<String> allowedCommands,
            List<String> blockedPatterns,
            int maxTimeout,
            KubectlPolicyProperties kubectl,
            boolean allowShellSyntax
    ) {
        public ExecToolProperties {
            // Setting any single jaiclaw.tools.exec.* key makes the binder build this
            // record from that key alone, so every other field must default here —
            // a null policy or a zero timeout would otherwise reach the exec tools.
            if (host == null || host.isBlank()) host = "sandbox";
            if (policy == null || policy.isBlank()) policy = "deny-dangerous";
            if (allowedCommands == null) allowedCommands = List.of();
            if (blockedPatterns == null) blockedPatterns = List.of("rm -rf /", "mkfs", "> /dev/sd");
            if (maxTimeout <= 0) maxTimeout = 300;
            if (kubectl == null) kubectl = KubectlPolicyProperties.DEFAULT;
        }

        public static final ExecToolProperties DEFAULT = new ExecToolProperties(
                "sandbox", "deny-dangerous", List.of(),
                List.of("rm -rf /", "mkfs", "> /dev/sd"), 300,
                KubectlPolicyProperties.DEFAULT, false
        );
    }

    /**
     * {@code jaiclaw.tools.exec.kubectl.*}.
     *
     * @param policy {@code read-only} (default since 2.0.0 — get, describe, logs, top,
     *               explain, api-resources, api-versions, version, and
     *               {@code config current-context|get-contexts|get-clusters|view}),
     *               {@code allowlist} (only {@code allowed-verbs}), or
     *               {@code unrestricted} (any verb; the 1.4.x default, now opt-in)
     */
    public record KubectlPolicyProperties(
            String policy,
            List<String> allowedVerbs,
            List<String> blockedVerbs
    ) {
        public KubectlPolicyProperties {
            if (policy == null || policy.isBlank()) policy = "read-only";
            if (allowedVerbs == null) allowedVerbs = List.of();
            if (blockedVerbs == null) blockedVerbs = List.of();
        }

        public static final KubectlPolicyProperties DEFAULT = new KubectlPolicyProperties(
                "read-only", List.of(), List.of()
        );
    }

    public record CodeToolsProperties(
            boolean workspaceBoundary
    ) {
        public static final CodeToolsProperties DEFAULT = new CodeToolsProperties(true);
    }
}
