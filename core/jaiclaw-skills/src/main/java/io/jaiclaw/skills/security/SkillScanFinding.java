package io.jaiclaw.skills.security;

/**
 * One thing the {@link SkillSecurityScanner} noticed in a skill's text.
 *
 * @param severity    how serious it is
 * @param category    stable kebab-case label (e.g. {@code invisible-unicode},
 *                    {@code prompt-injection}, {@code phone-home}) so callers
 *                    can group or suppress by kind
 * @param file        file the finding is in, relative to the skill directory
 *                    ({@code SKILL.md} for inline scans)
 * @param line        1-based line number, or 0 when the finding is about the
 *                    file as a whole
 * @param message     what was found, written for a human reviewer
 * @param evidence    the offending text with invisible characters made visible
 *                    (see {@link SkillSecurityScanner#visualize(String)}), or
 *                    decoded hidden content — never longer than a few hundred
 *                    characters
 * @param remediation what to do about it
 */
public record SkillScanFinding(
        SkillScanSeverity severity,
        String category,
        String file,
        int line,
        String message,
        String evidence,
        String remediation
) {
    public SkillScanFinding {
        if (severity == null) severity = SkillScanSeverity.INFO;
        if (category == null || category.isBlank()) category = "general";
        if (file == null) file = "";
        if (line < 0) line = 0;
        if (message == null) message = "";
        if (evidence == null) evidence = "";
        if (remediation == null) remediation = "";
    }

    /** {@code file:line} or just {@code file} when the line is unknown. */
    public String location() {
        return line > 0 ? file + ":" + line : file;
    }
}
