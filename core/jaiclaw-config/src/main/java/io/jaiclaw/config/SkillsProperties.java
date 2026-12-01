package io.jaiclaw.config;

import java.util.List;

public record SkillsProperties(
        List<String> allowBundled,
        boolean watchWorkspace,
        String workspaceDir,
        SecurityProperties security
) {
    public static final SkillsProperties DEFAULT = new SkillsProperties(
            List.of("*"), true, null, SecurityProperties.DEFAULT
    );

    public SkillsProperties {
        if (security == null) security = SecurityProperties.DEFAULT;
    }

    /**
     * {@code jaiclaw.skills.security.*} — the load-time security scan that every
     * SKILL.md passes through (see {@code SkillSecurityScanner}).
     *
     * @param mode        {@code block} (default) refuses skills with findings at or
     *                    above {@code blockAt} and logs why; {@code warn} loads them
     *                    and logs; {@code off} disables scanning
     * @param blockAt     lowest severity that blocks: info, low, medium, high
     *                    (default) or critical
     * @param toolEnabled whether to register the {@code skill_scan} agent tool
     *                    (default true)
     */
    public record SecurityProperties(
            String mode,
            String blockAt,
            boolean toolEnabled
    ) {
        public static final SecurityProperties DEFAULT = new SecurityProperties("block", "high", true);

        public SecurityProperties {
            if (mode == null || mode.isBlank()) mode = "block";
            if (blockAt == null || blockAt.isBlank()) blockAt = "high";
        }
    }
}
