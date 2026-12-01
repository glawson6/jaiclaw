package io.jaiclaw.skills.security;

import java.util.Locale;

/**
 * Severity of a {@link SkillScanFinding}, ordered from least to most serious.
 *
 * <p>The ordering is what {@link SkillScanPolicy} compares against, so new
 * constants must keep the ascending order.
 */
public enum SkillScanSeverity {
    INFO,
    LOW,
    MEDIUM,
    HIGH,
    CRITICAL;

    /** Whether this severity is at least as serious as {@code other}. */
    public boolean atLeast(SkillScanSeverity other) {
        return other != null && ordinal() >= other.ordinal();
    }

    /**
     * Parses a case-insensitive name, returning {@code fallback} for null,
     * blank or unknown input rather than throwing — configuration typos must
     * not take the agent down.
     */
    public static SkillScanSeverity parse(String name, SkillScanSeverity fallback) {
        if (name == null || name.isBlank()) return fallback;
        try {
            return valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }
}
