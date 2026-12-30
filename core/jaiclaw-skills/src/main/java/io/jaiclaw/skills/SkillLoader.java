package io.jaiclaw.skills;

import io.jaiclaw.core.skill.SkillDefinition;
import io.jaiclaw.skills.security.SkillScanPolicy;
import io.jaiclaw.skills.security.SkillScanReport;
import io.jaiclaw.skills.security.SkillSecurityScanner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Loads skill definitions from bundled resources and workspace directories.
 * Skills are markdown files (SKILL.md) with optional YAML frontmatter.
 *
 * <p>Every skill file passes through {@link SkillSecurityScanner} before it is
 * parsed. What happens with the findings is decided by the {@link SkillScanPolicy}
 * (default: refuse the skill at HIGH or above and log the findings at ERROR;
 * log milder findings at WARN). Skill text goes straight into the model's
 * context, so a skill carrying invisible characters, injected instructions or
 * exfiltration commands is a prompt-injection vector, not a config error — the
 * gate exists so that a human never has to spot those by eye.
 */
public class SkillLoader {

    private static final Logger log = LoggerFactory.getLogger(SkillLoader.class);
    private static final String SKILLS_RESOURCE_PATH = "/skills/";
    private static final String SKILL_FILE_SUFFIX = "SKILL.md";
    /** Sidecar written beside a learned skill by {@code jaiclaw-learning}. */
    private static final String LEARNED_SIDECAR_FILE = ".jaiclaw-learning.json";

    private final SkillMarkdownParser parser = new SkillMarkdownParser();
    private final SkillEligibilityChecker eligibilityChecker;
    private final SkillSecurityScanner scanner = new SkillSecurityScanner();
    private final SkillScanPolicy scanPolicy;

    public SkillLoader() {
        this(new SkillEligibilityChecker());
    }

    public SkillLoader(SkillEligibilityChecker eligibilityChecker) {
        this(eligibilityChecker, SkillScanPolicy.DEFAULT);
    }

    /**
     * @param eligibilityChecker platform / binary eligibility filter
     * @param scanPolicy         what to do with security-scan findings; null means
     *                           {@link SkillScanPolicy#DEFAULT}
     */
    public SkillLoader(SkillEligibilityChecker eligibilityChecker, SkillScanPolicy scanPolicy) {
        this.eligibilityChecker = eligibilityChecker;
        this.scanPolicy = scanPolicy == null ? SkillScanPolicy.DEFAULT : scanPolicy;
    }

    public SkillScanPolicy scanPolicy() {
        return scanPolicy;
    }

    /**
     * Load bundled skills from classpath resources under /skills/.
     *
     * <p>Every classpath entry with a {@code /skills/} directory contributes, so a
     * module jar (e.g. jaiclaw-reminders) can bundle skills next to jaiclaw-skills.
     * When two entries bundle a skill with the same name, the first on the
     * classpath wins.
     */
    public List<SkillDefinition> loadBundled() {
        var skills = new ArrayList<SkillDefinition>();
        try {
            ClassLoader classLoader = getClass().getClassLoader();
            var resources = classLoader.getResources(SKILLS_RESOURCE_PATH.substring(1));
            if (!resources.hasMoreElements()) {
                log.debug("No bundled skills directory found on classpath");
                return skills;
            }
            while (resources.hasMoreElements()) {
                var resource = resources.nextElement();
                try {
                    loadBundledFrom(resource.toURI(), skills);
                } catch (Exception e) {
                    log.warn("Failed to load bundled skills from {}", resource, e);
                }
            }
        } catch (Exception e) {
            log.warn("Failed to load bundled skills", e);
        }
        return filterEligible(dedupeByName(skills));
    }

    private void loadBundledFrom(java.net.URI uri, List<SkillDefinition> target) throws IOException {
        Path skillsPath;
        if (uri.getScheme().equals("jar")) {
            // Running from JAR — get existing filesystem (opened by Spring Boot's
            // launcher) or create a new one if not yet opened.
            try {
                FileSystems.getFileSystem(uri);
            } catch (FileSystemNotFoundException e) {
                FileSystems.newFileSystem(uri, java.util.Map.of());
            }
            skillsPath = Paths.get(uri);
        } else {
            skillsPath = Paths.get(uri);
        }

        try (Stream<Path> paths = Files.walk(skillsPath, 2)) {
            paths.filter(p -> p.getFileName() != null
                            && p.getFileName().toString().endsWith(SKILL_FILE_SUFFIX))
                    .forEach(p -> loadSkillFile(p, target));
        }
    }

    private static List<SkillDefinition> dedupeByName(List<SkillDefinition> skills) {
        var byName = new LinkedHashMap<String, SkillDefinition>();
        for (SkillDefinition skill : skills) {
            if (byName.putIfAbsent(skill.name(), skill) != null) {
                log.debug("Skipping duplicate bundled skill '{}' (an earlier classpath entry provides it)",
                        skill.name());
            }
        }
        return new ArrayList<>(byName.values());
    }

    /**
     * Load skills from an external directory (e.g., workspace .jaiclaw/skills/).
     */
    public List<SkillDefinition> loadFromDirectory(Path skillsDir) {
        var skills = new ArrayList<SkillDefinition>();
        if (!Files.isDirectory(skillsDir)) {
            log.debug("Skills directory does not exist: {}", skillsDir);
            return skills;
        }

        try (Stream<Path> paths = Files.walk(skillsDir, 3)) {
            paths.filter(p -> p.getFileName().toString().endsWith(SKILL_FILE_SUFFIX))
                    .forEach(p -> loadSkillFile(p, skills));
        } catch (IOException e) {
            log.warn("Failed to load skills from {}", skillsDir, e);
        }
        return filterEligible(skills);
    }

    /**
     * Loads agent-authored skills written by {@code jaiclaw-learning}, from
     * {@code {learnedDir}/{tenantId}/{skillName}/SKILL.md}.
     *
     * <p>Skills whose sidecar marks them {@code ARCHIVED} are <strong>skipped</strong>.
     * The curator archives a skill by editing its sidecar rather than deleting the
     * directory — a skill the agent wrote records what it learned, and erasing that
     * to save disk would be destroying evidence. Honouring the lifecycle here is
     * what makes archiving take effect.
     *
     * <p>Lifecycle is read from the sidecar with a tiny hand-rolled scan rather than
     * a JSON dependency: {@code jaiclaw-skills} is on every adopter's classpath and
     * this reads exactly one field. An unreadable or absent sidecar is treated as
     * ACTIVE — a skill on disk should load unless something positively says not to.
     *
     * @param learnedDir base directory learned skills live under; null or missing
     *                   yields an empty list
     * @param tenantId   tenant whose skills to load; null means {@code default}
     */
    public List<SkillDefinition> loadLearned(Path learnedDir, String tenantId) {
        if (learnedDir == null) return List.of();
        Path tenantDir = learnedDir.resolve(safeTenant(tenantId));
        if (!Files.isDirectory(tenantDir)) {
            log.debug("No learned skills directory for tenant {}: {}", tenantId, tenantDir);
            return List.of();
        }

        var skills = new ArrayList<SkillDefinition>();
        int archived = 0;
        try (Stream<Path> dirs = Files.list(tenantDir)) {
            for (Path skillDir : dirs.filter(Files::isDirectory).toList()) {
                Path skillFile = skillDir.resolve(SKILL_FILE_SUFFIX);
                if (!Files.isRegularFile(skillFile)) continue;
                if (isArchived(skillDir)) {
                    archived++;
                    continue;
                }
                loadSkillFile(skillFile, skills);
            }
        } catch (IOException e) {
            // A broken learned-skills directory must not stop the agent starting.
            log.warn("Failed to load learned skills from {}", tenantDir, e);
            return List.of();
        }

        List<SkillDefinition> eligible = filterEligible(skills);
        if (!eligible.isEmpty() || archived > 0) {
            log.info("Loaded {} learned skill(s) for tenant {} ({} archived, skipped)",
                    eligible.size(), tenantId == null ? "default" : tenantId, archived);
        }
        return eligible;
    }

    /**
     * Whether a learned skill's sidecar marks it ARCHIVED.
     *
     * <p>Fails open: any problem reading the sidecar yields {@code false}, so a
     * skill loads unless the sidecar positively says it is archived.
     */
    private boolean isArchived(Path skillDir) {
        Path sidecar = skillDir.resolve(LEARNED_SIDECAR_FILE);
        if (!Files.isRegularFile(sidecar)) return false;
        try {
            String json = Files.readString(sidecar, java.nio.charset.StandardCharsets.UTF_8);
            int k = json.indexOf("\"lifecycle\"");
            if (k < 0) return false;
            int colon = json.indexOf(':', k);
            if (colon < 0) return false;
            int open = json.indexOf('"', colon);
            if (open < 0) return false;
            int close = json.indexOf('"', open + 1);
            if (close < 0) return false;
            return "ARCHIVED".equalsIgnoreCase(json.substring(open + 1, close).trim());
        } catch (IOException | RuntimeException e) {
            log.debug("Unreadable learned-skill sidecar at {} — treating as active", sidecar);
            return false;
        }
    }

    /** Mirrors the sanitisation the learning module applies when writing. */
    private static String safeTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) return "default";
        String cleaned = tenantId.trim().toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^a-z0-9._-]", "_");
        if (cleaned.equals(".") || cleaned.equals("..")) return "_" + cleaned;
        return cleaned.length() > 128 ? cleaned.substring(0, 128) : cleaned;
    }

    /**
     * Load skills according to configuration: filtered bundled skills merged with
     * workspace skills, where workspace skills override same-name bundled ones.
     *
     * @param allowBundled which bundled skills to include: ["*"] for all, [] for none,
     *                     or specific names like ["coding", "github"]
     * @param workspaceDir external directory for custom/override skills, or null to skip
     * @return merged skill list with workspace overrides applied
     */
    public List<SkillDefinition> loadConfigured(List<String> allowBundled, String workspaceDir) {
        List<SkillDefinition> bundled = loadBundledFiltered(allowBundled);

        List<SkillDefinition> workspace = workspaceDir != null
                ? loadFromDirectory(Path.of(workspaceDir))
                : List.of();

        // Merge: workspace overrides bundled by name
        var merged = new LinkedHashMap<String, SkillDefinition>();
        bundled.forEach(s -> merged.put(s.name(), s));
        workspace.forEach(s -> merged.put(s.name(), s));

        var result = List.copyOf(merged.values());
        log.info("Loaded {} skills ({} bundled, {} workspace, {} after merge)",
                result.size(), bundled.size(), workspace.size(), result.size());
        return result;
    }

    /**
     * Load all skills from both bundled and workspace directories.
     */
    public List<SkillDefinition> loadAll(Path workspaceSkillsDir) {
        var all = new ArrayList<SkillDefinition>();
        all.addAll(loadBundled());
        if (workspaceSkillsDir != null) {
            all.addAll(loadFromDirectory(workspaceSkillsDir));
        }
        log.info("Loaded {} skills total", all.size());
        return List.copyOf(all);
    }

    private List<SkillDefinition> loadBundledFiltered(List<String> allowBundled) {
        if (allowBundled == null || allowBundled.contains("*")) {
            return loadBundled();
        }
        if (allowBundled.isEmpty()) {
            return List.of();
        }
        var allowed = Set.copyOf(allowBundled);
        return loadBundled().stream()
                .filter(s -> allowed.contains(s.name()))
                .toList();
    }

    private void loadSkillFile(Path path, List<SkillDefinition> target) {
        try {
            String content = Files.readString(path, StandardCharsets.UTF_8);
            String filename = path.getFileName().toString();
            if (!passesSecurityGate(path, content)) {
                return;
            }
            var skill = parser.parse(filename, content);
            target.add(skill);
            log.debug("Loaded skill: {}", skill.name());
        } catch (Exception e) {
            log.warn("Failed to parse skill file: {}", path, e);
        }
    }

    /**
     * Runs the security scanner and applies the policy. Returns {@code false}
     * when the skill must not be loaded.
     *
     * <p>For skills on the default filesystem the whole skill directory is
     * scanned (helper scripts and sibling files count); skills inside a jar
     * are scanned from their {@code SKILL.md} content only. A scanner failure
     * is a refusal in {@code block} mode — a skill that cannot be scanned must
     * not reach the model, and a skill package that <em>makes</em> the scanner
     * fail is itself suspect — and a WARN-and-load in {@code warn} mode. The
     * agent keeps starting either way; only that skill is affected.
     */
    private boolean passesSecurityGate(Path path, String content) {
        if (!scanPolicy.enabled()) return true;
        SkillScanReport report;
        try {
            Path parent = path.getParent();
            boolean onDisk = path.getFileSystem() == FileSystems.getDefault();
            if (onDisk && parent != null && Files.isDirectory(parent)) {
                report = scanner.scanDirectory(parent);
            } else {
                report = scanner.scan(path.toString(), content);
            }
        } catch (Exception e) {
            if (scanPolicy.mode() == SkillScanPolicy.Mode.BLOCK) {
                log.error("REFUSING to load skill {} — security scan could not run (mode=block). "
                        + "Set jaiclaw.skills.security.mode=warn to load unscanned skills.", path, e);
                return false;
            }
            log.warn("Skill security scan failed for {} — loading without a scan (mode={})", path, scanPolicy.mode(), e);
            return true;
        }
        switch (scanPolicy.decide(report)) {
            case BLOCK -> {
                log.error("REFUSING to load skill {} — security scan verdict {}. Findings:\n{}"
                        + "Set jaiclaw.skills.security.mode=warn to load anyway after reviewing, or fix the skill.",
                        path, report.summary(), report.toText());
                return false;
            }
            case LOAD_WITH_WARNING -> {
                if (report.hasFindingAtLeast(scanPolicy.blockAt())) {
                    log.warn("Skill {} loaded with security findings at or above {} (mode=warn): {}\n{}",
                            path, scanPolicy.blockAt(), report.summary(), report.toText());
                } else {
                    log.info("Skill {} loaded with review-level security notes: {} — run skill_scan for details",
                            path, report.summary());
                    log.debug("Skill {} security findings:\n{}", path, report.toText());
                }
            }
            case LOAD -> {
                if (!report.findings().isEmpty()) {
                    log.debug("Skill {} security scan: {}", path, report.summary());
                }
            }
        }
        return true;
    }

    private List<SkillDefinition> filterEligible(List<SkillDefinition> skills) {
        return skills.stream()
                .filter(eligibilityChecker::isEligible)
                .toList();
    }
}
