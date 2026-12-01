# JaiClaw 1.4.0 Release Notes

**Release Date:** 2026-11-30
**Distribution:** Maven Central + TapTech Nexus (`tooling.taptech.net`)

> 1.4.0 is the **skill-security** release. It adds a **deterministic security
> scanner for skills** — every `SKILL.md` is scanned for hidden text, injected
> instructions and exfiltration commands before it reaches the model, and the
> same engine ships as an agent tool and as a Claude Code skill-pack. The
> dependency line moves to Spring Boot 4.1.3 (Spring Security 7.1.3, which
> closes five CVEs published 2026-11-19), Embabel 1.5.4, and a set of CVE pins
> found by the 2026-11-16 / 2026-11-30 security scans. Spring AI stays at 2.0.1
> on purpose — see "Deferred". **`jaiclaw.security.default-tool-profile` still
> defaults to `FULL`**; the flip to `MINIMAL` was built and verified for this
> release and then held back — see "Deferred to 1.5.0" for why and for the
> one-line opt-in.

## Highlights — skill security scanning

A skill is prose that lands in the model's context, so a hostile skill is a
prompt-injection vector rather than a configuration mistake, and the payload is
built to be invisible to a person reading the rendered Markdown: Unicode TAG
characters that render as nothing, zero-width runs, bidi overrides, HTML
comments and `display:none` spans, base64 "config", link text that lies about
its target. 1.4.0 ships one pure-Java scanner,
`io.jaiclaw.skills.security.SkillSecurityScanner`, and exposes it in three places
so the verdict is the same everywhere:

- **`SkillLoader` gate.** Every `SKILL.md` — bundled, workspace, learned — is
  scanned before it is parsed. The default policy
  (`jaiclaw.skills.security.mode=block`, `block-at=high`) refuses skills with a
  HIGH or CRITICAL finding and logs the findings at ERROR; MEDIUM findings load
  with a WARN. For skills on disk the whole skill directory is scanned, so a
  helper script or a sibling `.env` counts. `mode=warn` loads everything and
  logs; `mode=off` disables the gate. `BundledSkillsSecuritySpec` asserts every
  bundled skill is clean at HIGH+.
- **`skill_scan` agent tool** (CODING and FULL profiles; opt out with
  `jaiclaw.skills.security.tool-enabled=false`). Takes `path` (a `SKILL.md` or a
  skill directory) or `content` (pasted text) and returns PASS / REVIEW / REJECT
  with each finding's location, the decoded hidden content and a remediation.
  Paths are confined to the workspace and `~/.jaiclaw`, symlinks are not
  followed, and only skills can be scanned, so it cannot be turned into a file
  reader. The new bundled skill `skill-security-scan` tells the agent when and
  how to use it.
- **Claude Code skill-pack** at `core/jaiclaw-skills/skill-pack/`: a JBang script
  (`scripts/SkillScan.java`) that compiles the same scanner from source via
  `//SOURCES`, a Claude Code `SKILL.md`, a local marketplace manifest and
  `build-skill-zip.sh` for a self-contained zip. Exit code 2 at the `--fail-on`
  threshold makes it usable as a CI gate.

What it detects: invisible Unicode (TAG / zero-width / bidi / private-use /
control characters and their escape forms, with hidden payloads decoded), hidden
markup, instruction-override and concealment phrases, role-spoofing tokens,
beacon and paste endpoints, raw-IP and credentialed URLs, uploads that read
secrets or credential files, DNS exfiltration, pipe-to-shell and decode-and-run
installs, reverse shells, persistence hooks, destructive commands,
anti-forensics, obfuscation, base64/hex blobs (decoded and re-scanned),
hard-coded credentials (masked in the report), homoglyphs, and structural tricks
(`alwaysInclude: true`, suspicious `requiredBins`, whitespace padding, deceptive
links, binaries in the package). Bounds: 2 MB per file, 200 files, depth 4,
200-character evidence excerpts. Documentation: `docs/user/SKILLS.md` § "Vetting
third-party skills", `docs/user/AUTHORING-SKILLS.md`.

## Highlights — dependency and security refresh

- **Spring Boot 4.1.2 → 4.1.3.** Moves managed Spring Framework to 7.0.11 and
  **Spring Security to 7.1.3**, which fixes CVE-2026-59333 (HIGH,
  `IpAddressMatcher` ignores address family), CVE-2026-59331 (HIGH, RSocket
  basic-auth unbounded allocation), CVE-2026-59330 (HIGH, WebAuthn counter
  check), CVE-2026-59273 (MEDIUM, `ELRequestMatcher` SpEL RCE) and
  CVE-2026-59329 (LOW, reactive auth-manager timing). JaiClaw's own code uses
  none of those components; adopters on the same BOM may. Boot 4.1.3 also
  manages jline 3.30.13, whose FFM provider is Java 22 bytecode — see Bug fixes
  for the `maven-plugin-plugin` consequence.
- **Embabel 1.5.3 → 1.5.4.** Anthropic message-ordering fix, Claude 5 / Opus 4.7
  sampling-parameter fix, native thinking for Claude 5.x, `AnthropicModelFactory`
  leak fix, Spring Shell 4, duplicate-tool-registration guard. Still compiled
  against Spring Boot 4.1.1 / Spring AI 2.0.1 / Anthropic SDK 2.40.1.
- **`jinjava` 2.8.3 → 2.8.5 (pinned at the root).** Embabel's
  `embabel-common-textio` bundles jinjava, and 2.8.3 shipped an **unrelocated
  jsoup 1.15.3** inside its jar — CVE-2026-75140 (7.5, `XmlTreeBuilder` heap
  exhaustion) and CVE-2026-71497 (5.3, `Cleaner` markup bypass) — on the
  classpath of every Embabel-dependent module regardless of the direct jsoup
  pin. 2.8.5 relocates a 1.23.2 copy under `jinjava.org.jsoup`. The pin must
  stay as long as Embabel declares 2.8.3.
- **jsoup 1.23.2 → 1.24.1, Guava → 33.8.0-jre** (CVE-2026-102554, native
  deserialization — unreachable in JaiClaw but closed), **org.json → 20260814**
  (CVE-2026-59171, `JSONTokener` BigInteger — via Jedis), **jline-reader 3.30.6
  → 3.30.15** in `jaiclaw-perplexity` and `jaiclaw-skill-creator`
  (CVE-2026-77420, local ReDoS via `HISTORY_IGNORE`).
- **JJWT single-sourced** at 0.13.0 through a root `jjwt.version` property and
  `<dependencyManagement>`; `jaiclaw-security` (0.13.0 hardcoded) and
  `jaiclaw-tools-security` (0.12.6) no longer disagree.
- **Groovy 5.0.8 → 5.1.3, Playwright 1.63.0 → 1.65.1, GitHub Copilot SDK 1.0.23
  → 1.0.34, LINE Bot SDK 9.15.0 → 10.2.0** (10.0 made `WebhookParser`,
  `HttpRequestBody`, `HttpResponseBody` final — JaiClaw's adapter does not
  subclass them), **OkHttp `mockwebserver` 4.12.0 → 5.5.1** (test scope; the
  LINE SDK's own transitive OkHttp 4.12.0 is unaffected and OSV-clean),
  **maven-surefire 3.6.1, jacoco 0.8.16**.
- **Pipeline Studio frontend:** `js-yaml` 4.1.0 → 4.3.2 (GHSA-mh29-5h37-fv8m
  prototype pollution via `<<` merge; two quadratic-DoS advisories), Vite 6 → 8,
  Vitest 2 → 5, `@vitejs/plugin-react` 6, ESLint 9.39, jest-dom 7 with the
  Vitest matcher entry point, Node pinned to v22.23.5 / npm 10.9.9. `npm audit`
  reports **0 advisories** (was 3 High in the shipped bundle and 2 Critical in
  the dev toolchain).

## Breaking changes

### Skills with HIGH-severity scan findings are refused at load time

`SkillLoader` now refuses any `SKILL.md` (bundled, workspace or learned) whose
scan has a HIGH or CRITICAL finding, and logs the findings at ERROR. A skill
that loaded in 1.3.x can therefore be missing in 1.4.0 — the log names the file,
the line and the fix. Set `jaiclaw.skills.security.mode=warn` to load it anyway
while you review, or `off` to disable scanning. All bundled skills are clean.

### `SkillsProperties` gained a component

`io.jaiclaw.config.SkillsProperties` is now a four-component record
(`allowBundled, watchWorkspace, workspaceDir, security`). Code that constructed
it positionally must pass a `SkillsProperties.SecurityProperties` (or `null`,
which the compact constructor replaces with the default). `SkillsProperties.DEFAULT`
is unchanged. `SkillLoader` gained a `(SkillEligibilityChecker, SkillScanPolicy)`
constructor; the existing constructors still work and use the default policy.

## Deferred to 1.5.0

- **`jaiclaw.security.default-tool-profile` → `MINIMAL`.** The flip promised in
  the 1.2.0 and 1.3.0 notes was implemented for 1.4.0 (property default,
  `GatewayService` field default, starter logging, 22 tool-bearing examples
  opting into `FULL` explicitly) and passed the full suite, then was **held back
  at release time** so that 1.4.0 is additive for every adopter: the scanner and
  the dependency refresh carry no migration, and a tool-surface change deserves
  a release of its own with a longer lead. It is the first item for 1.5.0.
  **Opt in now** — `MINIMAL` grants `file_read`, `web_search`, `web_fetch`,
  `tool_search`, ASCII rendering, `glob`/`grep`, read-only task and wiki tools;
  the 1.3.x startup warning still fires while the property is unset:

  ```yaml
  jaiclaw:
    security:
      default-tool-profile: MINIMAL
  ```
- **Spring AI 2.0.3** (2026-11-20) fixes 13 CVEs, three of which touch artifacts
  JaiClaw ships (CVE-2026-59337 LOW prompt-at-WARN logging, CVE-2026-59336 LOW
  Bedrock media-URL SSRF blocklist, CVE-2026-59339 HIGH `FilterExpressionTextParser`
  — the last is on the classpath but JaiClaw builds filters with
  `FilterExpressionBuilder` and never parses text). 2.0.3 moves the Anthropic
  Java SDK to 2.75; 2.0.2 (SDK 2.72) broke Embabel's Anthropic client behind an
  Anthropic-compatible proxy on 2026-10-26, so 2.0.3 is held until the e2e trial
  passes. **Adopters: do not pass user text to `SearchRequest.filterExpression(String)`**
  until Spring AI ≥ 2.0.3.
- **Spring Boot 4.2 / Spring Framework 7.1 / Spring Security 7.2 / Spring AI 2.1 /
  Spring Cloud 2026.0** — shipped 2026-11-19/20 as one train; Embabel 1.5.4 is
  built on Boot 4.1.1 and no Boot 4.2 Embabel exists.
- Part E Logto adapter; per-tool OAuth scopes; the A2A / checkpoint /
  session-primitive scope in `docs/issues/IMPLEMENTATION-PLAN-1.3.0.md`.
- GitHub Copilot SDK v2 (`com.microsoft:copilot-sdk` 2.0.4) — package
  relocation, in-process runtime, and removal of the API behind
  `jaiclaw.copilot.cli.url`; needs its own change.
- `drools-mvel` → `drools-engine`; openhtmltopdf 1.2.x so `jaiclaw-html-pdf` can
  drop PDFBox 2.0.32.

## Known limitations

- Everything listed for 1.3.1 still applies: the audit hash chain cannot detect
  tail truncation; SMS cannot verify Twilio signatures; approval requests are not
  persisted; the approval prompt shows all tool arguments; an approver without
  `user-id` is any participant; `CachingSecretsProvider` caches a tenant-scoped
  miss; prompt redaction is an SPI you must invoke; `RedisTaskStoreContractSpec`
  and the SEV-005b `@PendingFeature` remain skipped by design.
- The skill scanner is deterministic and pattern-based: it finds what is hidden
  or encoded, not what is merely persuasive. A REVIEW verdict means read the
  skill; a PASS does not mean trust it.
- Spring Shell's managed `org.jline:jline` 3.30.13 (shell, cli) is still in the
  CVE-2026-77420 range; the fix (3.30.15) is Boot/Shell-managed and arrives with
  a Spring Shell/Boot patch. Local-only, requires a hostile shell configuration.
- The CVE scan for this release ran against the cached NVD database (data
  horizon **2026-06-15**) with a live OSV.dev cross-check of all 682 resolved
  Maven coordinates; there is still no NVD API key in the project. 0 unsuppressed
  NVD findings across 11,823 dependency entries, with that caveat.
- Other 1.3.x security-report items that are still open — caller-supplied
  `tenantId` on the REST pipeline trigger and two native tools, `kubectl`
  defaulting to `unrestricted`, blank-role authorization gates admitting
  anonymous callers, webhook verification off by default, the starter not pulling
  `jaiclaw-security` — are tracked in `security-report-2026-11-30.md` and are
  1.5.0 work.

## Dependency updates

| Dependency | 1.3.1 | 1.4.0 |
|---|---|---|
| Spring Boot | 4.1.2 | **4.1.3** (Framework 7.0.11, Security 7.1.3, Tomcat 11.0.27, jline 3.30.13) |
| Spring AI | 2.0.1 | 2.0.1 (held — see Deferred) |
| Embabel Agent | 1.5.3 | **1.5.4** |
| Spring Shell / Spring Cloud / Camel | 4.0.3 / 2025.1.4 / 4.23.0 | unchanged (4.0.4 and 2025.1.5 shipped 2026-11-19/20 and are safe follow-ups) |
| jinjava (root pin, via Embabel) | 2.8.3 (unrelocated jsoup 1.15.3) | **2.8.5** (relocated jsoup 1.23.2) |
| jsoup | 1.23.2 | **1.24.1** |
| Guava | 33.3.1-jre / 33.4.0-android | **33.8.0-jre** |
| org.json | 20251224 | **20260814** |
| JJWT | 0.13.0 + 0.12.6 | **0.13.0** (root `jjwt.version`) |
| jline-reader (perplexity, skill-creator) | 3.30.6 | **3.30.15** |
| Groovy | 5.0.8 | **5.1.3** |
| Playwright | 1.63.0 | **1.65.1** |
| GitHub Copilot SDK | 1.0.23 | **1.0.34** |
| LINE Bot SDK | 9.15.0 | **10.2.0** |
| OkHttp (`mockwebserver`, test) | 4.12.0 | **5.5.1** |
| maven-surefire-plugin / jacoco | 3.6.0 / 0.8.15 | **3.6.1 / 0.8.16** |
| Studio frontend | js-yaml 4.1.0, Vite 6.0.7, Vitest 2.1.8, Node 20.11 | **js-yaml 4.3.2, Vite 8.3.8, Vitest 5.1.0, Node 22.23.5** |

## Bug fixes

- **`jaiclaw-maven-plugin` descriptor pinned to Java 21.** Boot 4.1.3's jline
  3.30.13 ships its FFM terminal provider as Java 22 bytecode;
  `maven-plugin-plugin` in `requiredJavaVersion=auto` mode took the highest
  class-file version on the plugin classpath and stamped
  `<requiredJavaVersion>22</requiredJavaVersion>` on the descriptor, so every
  example's `jaiclaw:analyze` execution failed on JDK 21. The descriptor now
  declares `${java.version}`.
- Pipeline Studio test setup imports `@testing-library/jest-dom/vitest` and adds
  a `vitest-axe.d.ts` augmentation so `toHaveNoViolations` type-checks under
  Vitest 5.

## Security fixes

- Spring Security 7.1.3 via Boot 4.1.3: CVE-2026-59273, CVE-2026-59329,
  CVE-2026-59330, CVE-2026-59331, CVE-2026-59333.
- jinjava 2.8.5: CVE-2026-75140, CVE-2026-71497 (bundled jsoup).
- Guava 33.8.0: CVE-2026-102554. org.json 20260814: CVE-2026-59171.
  jline-reader 3.30.15: CVE-2026-77420.
- Studio frontend: GHSA-mh29-5h37-fv8m, GHSA-h67p-54hq-rp68,
  GHSA-52cp-r559-cp3m (js-yaml); fast-uri, nanoid and the Vite/Vitest
  dev-server advisories via the toolchain upgrade.
- New control: skill security scanning at load time (`jaiclaw.skills.security.*`).

## Documentation corrections

- `SECURITY.md`, `docs/user/VERSIONS.md`, `docs/user/OPERATIONS.md`,
  `docs/user/API-KEY-AUTHENTICATION.md` and `docs/compliance/soc2.md` now say
  the `default-tool-profile` flip lands in **1.5.0** (the API-key guide still
  said 1.3.0).
- `docs/user/SKILLS.md` gains "Vetting third-party skills";
  `docs/user/AUTHORING-SKILLS.md` adds the scan step to the authoring loop.
- `CLAUDE.md` "Version Alignment" reflects 1.4.0 / Embabel 1.5.4 / Boot 4.1.3.
