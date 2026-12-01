///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21
//SOURCES ../../../../../../src/main/java/io/jaiclaw/skills/security/SkillScanSeverity.java
//SOURCES ../../../../../../src/main/java/io/jaiclaw/skills/security/SkillScanFinding.java
//SOURCES ../../../../../../src/main/java/io/jaiclaw/skills/security/SkillScanReport.java
//SOURCES ../../../../../../src/main/java/io/jaiclaw/skills/security/SkillSecurityScanner.java

import io.jaiclaw.skills.security.SkillScanReport;
import io.jaiclaw.skills.security.SkillScanSeverity;
import io.jaiclaw.skills.security.SkillSecurityScanner;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Command-line front end for JaiClaw's {@code SkillSecurityScanner}, so Claude
 * Code (or any shell) can vet a skill before installing it. Compiles the
 * scanner straight from the JaiClaw sources via {@code //SOURCES} — no jar,
 * no Maven, no network after JBang's own JDK bootstrap.
 *
 * <pre>
 *   jbang SkillScan.java path/to/skill-dir            # directory containing SKILL.md
 *   jbang SkillScan.java path/to/SKILL.md             # single file
 *   jbang SkillScan.java a/ b/ c/SKILL.md             # several
 *   jbang SkillScan.java --json path/to/skill-dir     # machine-readable
 *   jbang SkillScan.java --fail-on=medium path/       # exit 2 at MEDIUM+ (default high)
 *   cat SKILL.md | jbang SkillScan.java -              # read from stdin
 * </pre>
 *
 * Exit codes: 0 = nothing at or above the fail-on threshold, 2 = at least one
 * finding at or above it, 1 = usage or I/O error. The threshold is for CI use;
 * the verdict in the report (PASS / REVIEW / REJECT) is what a reviewer reads.
 */
public class SkillScan {

    public static void main(String[] args) throws IOException {
        boolean json = false;
        SkillScanSeverity failOn = SkillScanSeverity.HIGH;
        List<String> targets = new ArrayList<>();
        for (String a : args) {
            if (a.equals("--json")) json = true;
            else if (a.startsWith("--fail-on=")) failOn = SkillScanSeverity.parse(a.substring("--fail-on=".length()), SkillScanSeverity.HIGH);
            else if (a.equals("-h") || a.equals("--help")) { usage(); return; }
            else targets.add(a);
        }
        if (targets.isEmpty()) {
            usage();
            System.exit(1);
        }

        SkillSecurityScanner scanner = new SkillSecurityScanner();
        List<SkillScanReport> reports = new ArrayList<>();
        for (String t : targets) {
            if (t.equals("-")) {
                String content = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
                reports.add(scanner.scan("stdin:SKILL.md", content));
                continue;
            }
            Path p = Path.of(t);
            if (!Files.exists(p)) {
                System.err.println("No such path: " + p);
                System.exit(1);
            }
            reports.add(scanner.scanSkill(p));
        }

        boolean failed = false;
        if (json) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < reports.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(reports.get(i).toJson());
            }
            System.out.println(sb.append(']'));
        } else {
            for (SkillScanReport r : reports) {
                System.out.print(r.toText());
                System.out.println();
            }
        }
        for (SkillScanReport r : reports) {
            if (r.hasFindingAtLeast(failOn)) failed = true;
        }
        System.exit(failed ? 2 : 0);
    }

    private static void usage() {
        System.err.println("""
                Usage: jbang SkillScan.java [--json] [--fail-on=info|low|medium|high|critical] <path>... | -

                  <path>  a SKILL.md file or a directory that contains one (sibling files are scanned too)
                  -       read SKILL.md text from stdin

                Exit 0 when nothing reaches the fail-on threshold (default high), 2 when something does, 1 on error.
                """);
    }
}
