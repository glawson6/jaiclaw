package io.jaiclaw.skills.security;

import java.util.Locale;

/**
 * What {@link io.jaiclaw.skills.SkillLoader} does with a {@link SkillScanReport}.
 *
 * <p>Bound from {@code jaiclaw.skills.security.mode} and
 * {@code jaiclaw.skills.security.block-at}. The default is {@link Mode#BLOCK}
 * at {@link SkillScanSeverity#HIGH}: a skill carrying hidden text, injected
 * instructions, exfiltration or remote-execution commands is refused and the
 * refusal is logged at ERROR with the findings; anything milder loads with a
 * WARN. Set {@code mode: warn} to log instead of refuse, {@code mode: off} to
 * disable scanning entirely.
 *
 * @param mode    OFF, WARN or BLOCK
 * @param blockAt lowest severity that triggers a block in BLOCK mode (also the
 *                threshold above which WARN mode logs at WARN rather than INFO)
 */
public record SkillScanPolicy(Mode mode, SkillScanSeverity blockAt) {

    public enum Mode { OFF, WARN, BLOCK }

    /** What the loader should do with a given report. */
    public enum Decision { LOAD, LOAD_WITH_WARNING, BLOCK }

    public static final SkillScanPolicy DEFAULT = new SkillScanPolicy(Mode.BLOCK, SkillScanSeverity.HIGH);
    public static final SkillScanPolicy OFF = new SkillScanPolicy(Mode.OFF, SkillScanSeverity.HIGH);

    public SkillScanPolicy {
        if (mode == null) mode = Mode.BLOCK;
        if (blockAt == null) blockAt = SkillScanSeverity.HIGH;
    }

    /** Lenient factory for configuration strings; unknown values fall back to the defaults. */
    public static SkillScanPolicy of(String mode, String blockAt) {
        Mode m = Mode.BLOCK;
        if (mode != null && !mode.isBlank()) {
            try {
                m = Mode.valueOf(mode.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                // keep the safe default
            }
        }
        return new SkillScanPolicy(m, SkillScanSeverity.parse(blockAt, SkillScanSeverity.HIGH));
    }

    public boolean enabled() {
        return mode != Mode.OFF;
    }

    public Decision decide(SkillScanReport report) {
        if (mode == Mode.OFF || report == null) return Decision.LOAD;
        boolean overThreshold = report.hasFindingAtLeast(blockAt);
        if (mode == Mode.BLOCK && overThreshold) return Decision.BLOCK;
        if (overThreshold || report.hasFindingAtLeast(SkillScanSeverity.MEDIUM)) {
            return Decision.LOAD_WITH_WARNING;
        }
        return Decision.LOAD;
    }
}
