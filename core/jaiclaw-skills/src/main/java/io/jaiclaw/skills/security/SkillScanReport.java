package io.jaiclaw.skills.security;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Result of scanning one skill (a single {@code SKILL.md} or a whole skill
 * directory).
 *
 * @param source   what was scanned — a path or a caller-supplied label
 * @param findings everything the scanner noticed, most severe first
 */
public record SkillScanReport(String source, List<SkillScanFinding> findings) {

    /** Three-way outcome a reviewer or a loader gate can act on directly. */
    public enum Verdict {
        /** Nothing above LOW — safe to load, notes are informational. */
        PASS,
        /** At least one MEDIUM — a human should look before loading. */
        REVIEW,
        /** At least one HIGH or CRITICAL — do not load. */
        REJECT
    }

    public SkillScanReport {
        if (source == null) source = "";
        List<SkillScanFinding> sorted = new ArrayList<>(findings == null ? List.of() : findings);
        sorted.sort(Comparator.comparing(SkillScanFinding::severity).reversed()
                .thenComparing(SkillScanFinding::file)
                .thenComparingInt(SkillScanFinding::line));
        findings = List.copyOf(sorted);
    }

    public static SkillScanReport empty(String source) {
        return new SkillScanReport(source, List.of());
    }

    public SkillScanSeverity maxSeverity() {
        SkillScanSeverity max = null;
        for (SkillScanFinding f : findings) {
            if (max == null || f.severity().atLeast(max)) max = f.severity();
        }
        return max;
    }

    public Verdict verdict() {
        SkillScanSeverity max = maxSeverity();
        if (max == null) return Verdict.PASS;
        if (max.atLeast(SkillScanSeverity.HIGH)) return Verdict.REJECT;
        if (max == SkillScanSeverity.MEDIUM) return Verdict.REVIEW;
        return Verdict.PASS;
    }

    public boolean hasFindingAtLeast(SkillScanSeverity threshold) {
        SkillScanSeverity max = maxSeverity();
        return max != null && max.atLeast(threshold);
    }

    public int count(SkillScanSeverity severity) {
        int n = 0;
        for (SkillScanFinding f : findings) if (f.severity() == severity) n++;
        return n;
    }

    public Map<SkillScanSeverity, Integer> counts() {
        Map<SkillScanSeverity, Integer> m = new EnumMap<>(SkillScanSeverity.class);
        for (SkillScanSeverity s : SkillScanSeverity.values()) m.put(s, count(s));
        return m;
    }

    /** Findings at or above {@code threshold}, most severe first. */
    public List<SkillScanFinding> findingsAtLeast(SkillScanSeverity threshold) {
        return findings.stream().filter(f -> f.severity().atLeast(threshold)).toList();
    }

    /** One-line summary, e.g. {@code REJECT (1 critical, 2 high, 0 medium, 1 low, 3 info)}. */
    public String summary() {
        return verdict() + " (" + count(SkillScanSeverity.CRITICAL) + " critical, "
                + count(SkillScanSeverity.HIGH) + " high, "
                + count(SkillScanSeverity.MEDIUM) + " medium, "
                + count(SkillScanSeverity.LOW) + " low, "
                + count(SkillScanSeverity.INFO) + " info)";
    }

    /** Human-readable report suitable for a chat reply or a log line block. */
    public String toText() {
        StringBuilder sb = new StringBuilder();
        sb.append("Skill scan: ").append(source).append('\n');
        sb.append("Verdict: ").append(summary()).append('\n');
        if (findings.isEmpty()) {
            sb.append("No findings.\n");
            return sb.toString();
        }
        for (SkillScanFinding f : findings) {
            sb.append('[').append(f.severity()).append("] ")
              .append(f.category()).append("  ")
              .append(f.location()).append("  ")
              .append(f.message()).append('\n');
            if (!f.evidence().isEmpty()) {
                sb.append("    > ").append(f.evidence()).append('\n');
            }
            if (!f.remediation().isEmpty()) {
                sb.append("    fix: ").append(f.remediation()).append('\n');
            }
        }
        return sb.toString();
    }

    /** Minimal JSON rendering with no library dependency (this module has none). */
    public String toJson() {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"source\":").append(quote(source))
          .append(",\"verdict\":\"").append(verdict()).append('"')
          .append(",\"maxSeverity\":").append(maxSeverity() == null ? "null" : "\"" + maxSeverity() + "\"")
          .append(",\"counts\":{");
        boolean first = true;
        for (Map.Entry<SkillScanSeverity, Integer> e : counts().entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append('"').append(e.getKey().name().toLowerCase()).append("\":").append(e.getValue());
        }
        sb.append("},\"findings\":[");
        first = true;
        for (SkillScanFinding f : findings) {
            if (!first) sb.append(',');
            first = false;
            sb.append("{\"severity\":\"").append(f.severity()).append('"')
              .append(",\"category\":").append(quote(f.category()))
              .append(",\"file\":").append(quote(f.file()))
              .append(",\"line\":").append(f.line())
              .append(",\"message\":").append(quote(f.message()))
              .append(",\"evidence\":").append(quote(f.evidence()))
              .append(",\"remediation\":").append(quote(f.remediation()))
              .append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.append('"').toString();
    }
}
