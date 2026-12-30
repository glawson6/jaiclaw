package io.jaiclaw.skills.security

import spock.lang.Specification

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Every bundled skill must pass the same gate third-party skills do. This spec
 * is the calibration harness as much as a regression test: if a legitimate
 * bundled skill trips a HIGH finding, either the skill or the scanner is wrong,
 * and the failure message says which finding so the right one gets fixed.
 */
class BundledSkillsSecuritySpec extends Specification {

    SkillSecurityScanner scanner = new SkillSecurityScanner()

    private static Path bundledSkillsDir() {
        // test-classes also has a skills/ dir (SkillLoaderSpec fixtures); scan the shipped one
        def dirs = BundledSkillsSecuritySpec.classLoader.getResources("skills").toList()
                .collect { Paths.get(it.toURI()) }
        def shipped = dirs.find { Files.isRegularFile(it.resolve("skill-security-scan/SKILL.md")) }
        assert shipped != null : "bundled skills directory not on the test classpath: ${dirs}"
        shipped
    }

    def "no bundled skill has a HIGH or CRITICAL finding"() {
        given:
        def dir = bundledSkillsDir()
        def offenders = [:]
        int scanned = 0

        when:
        Files.list(dir).filter { Files.isDirectory(it) }.sorted().forEach { skillDir ->
            def skillFile = skillDir.resolve("SKILL.md")
            if (!Files.isRegularFile(skillFile)) return
            scanned++
            def report = scanner.scanDirectory(skillDir)
            def bad = report.findingsAtLeast(SkillScanSeverity.HIGH)
            if (!bad.isEmpty()) {
                offenders[skillDir.fileName.toString()] = bad.collect { "[${it.severity()}] ${it.category()} ${it.location()} ${it.message()} > ${it.evidence()}" }
            }
        }

        then:
        scanned > 40
        assert offenders.isEmpty() : "Bundled skills with blocking findings:\n" + offenders.collect { k, v -> "  ${k}:\n    " + v.join("\n    ") }.join("\n")
    }

    def "the skill-security-scan skill itself is clean and loads under the default policy"() {
        given:
        def dir = bundledSkillsDir().resolve("skill-security-scan")

        expect:
        Files.isRegularFile(dir.resolve("SKILL.md"))
        scanner.scanDirectory(dir).verdict() != SkillScanReport.Verdict.REJECT
    }
}
