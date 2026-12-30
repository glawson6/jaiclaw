# Analysis: adopting the awesome-copilot `spring-boot-testing` skill in JaiClaw

**Status:** Analysis complete, nothing implemented | **Date:** 2026-12-03 | **Baseline:** `1fcdd028` on `main` | **Upstream:** [github/awesome-copilot `skills/spring-boot-testing`](https://github.com/github/awesome-copilot/tree/main/skills/spring-boot-testing) at commit `942a83b0` (2026-10-14), MIT licence | **Companions:** [`jaiclaw-enterprise-hardening-guide.md`](jaiclaw-enterprise-hardening-guide.md), [`jaiclaw-repository-split-guide.md`](jaiclaw-repository-split-guide.md)

Evidence labels follow the hardening guide: **V** = verified at the baseline by reading the file or running a read-only command on 2026-12-03; **A** = reported by an analysis agent on 2026-12-02 and not re-read line by line; **P** = proposal.

## 1. Question and verdict

**Question.** Can the `spring-boot-testing` skill be leveraged in JaiClaw, both as a skill and as part of JaiClaw's own testing?

**Verdict: adopt selectively, not verbatim.**

1. **Do not bundle it as a JaiClaw runtime skill.** The runtime cannot load its reference files, it would add about 2.1K tokens to every request in every app that loads all bundled skills, and JaiClaw's own scanner rejects it as shipped (§6).
2. **Use it as a contributor skill for Claude Code**, rewritten for Spock. JaiClaw has 613 Spock specs and no Mockito, AssertJ or JUnit-style Spring tests, so the skill's JUnit examples would push contributors toward the wrong style. A JaiClaw-specific `SKILL.md` that keeps the upstream references for the Spring mechanics fixes that; a draft is in Appendix A and passes the scanner.
3. **Harvest five of its practices into JaiClaw's own test suite** (§7): enforce the JaCoCo gate in CI, run or fold the Failsafe integration tests, cover the 9+ untested controllers with a `@WebMvcTest` slice, guard Testcontainers specs on Docker availability and move them to `@ServiceConnection`, and replace `TestRestTemplate` with `RestTestClient`.

## 2. What the skill is

- **Source (V).** `github/awesome-copilot`, `skills/spring-boot-testing/`, MIT licence. Added 2026-03-19 (#1085); last changed 2026-10-14 in a commit that added several Spring Boot skills and Boot 4 migration notes.
- **Structure (V).** A 208-line `SKILL.md` router (frontmatter `name` and `description` only) plus 15 reference files totalling 3,056 lines, loaded on demand: `assertj-basics`, `assertj-collections`, `context-caching`, `datajpatest`, `failsafe-integration-tests`, `instancio`, `mockitobean`, `mockmvc-classic`, `mockmvc-tester`, `restclienttest`, `resttestclient`, `sb4-migration`, `test-slices-overview`, `testcontainers-jdbc`, `webmvctest`.
- **Content (V).**
  - Spring Boot 4 first, with Boot 3 notes, and an explicit rule to read the project's versions and not upgrade implicitly.
  - JUnit 5/6, AssertJ and Mockito throughout (`@MockitoBean`, `given(...)`, `verify(...)`).
  - Test slices `@WebMvcTest`, `@DataJpaTest`, `@RestClientTest`, `@JsonTest`, and `@SpringBootTest` for full integration; a decision tree for choosing the narrowest slice.
  - `MockMvcTester` and `RestTestClient` as the modern APIs; Testcontainers 2.x with `@ServiceConnection`.
  - The Failsafe gotcha: `*IT` classes compile but never run unless Failsafe is bound in `<build><plugins>`.
  - Instancio for test data, context caching, an 80% JaCoCo target, test ordering (happy path, then edge cases, then errors) and a complexity rule of thumb (more than 5–7 tests for one method suggests refactoring).
  - It cross-references two other awesome-copilot skills (`spring-boot-4-migration`, `java-testcontainers`) that are not in this folder.

## 3. What JaiClaw testing is today

| Measure | Value | Label |
|---|---|---|
| Spock specs (`*Spec.groovy`) | 613 | V |
| Spock integration tests (`*IT.groovy`) | 3, all in `extensions/jaiclaw-identity` | V |
| Java test sources | 2: one JUnit Jupiter class (`core/jaiclaw-security-oidc/.../JwtDecoderConfigurationTest.java`) and one Spring config | V |
| Feature methods (static count of `def "..."`) | 4,679 | V |
| AssertJ, Mockito, `@MockitoBean`, `@MockBean`, `@SpringBean` | 0 files each | V |
| Spock `Mock(` / `Stub(` / `Spy(` | 779 / 55 / 5 uses; hand-rolled stubs in 62 specs | A |
| Spring test slices (`@WebMvcTest`, `@WebFluxTest`, `@DataJpaTest`, `@RestClientTest`, `@JsonTest`) | 0 | V |
| `MockMvcTester`, `RestTestClient`, `@ServiceConnection` | 0 | V |
| `ApplicationContextRunner` | 16 spec files | V |
| `@SpringBootTest` | 16 spec files (6 use `RANDOM_PORT`) | V / A |
| `TestRestTemplate` | 5 specs (kanban ×4, `PipelineHttpIntegrationSpec`) | V |
| Surefire includes | `**/*Spec.java`, `**/*Test.java` (`pom.xml:974-975`) | V |

House patterns (A): a nested `static class TestApp` with `@EnableAutoConfiguration` to boot Spring in a spec; controllers mostly tested by calling `new Controller(mocks)` and asserting the `ResponseEntity`; standalone MockMvc in three specs (`PipelineStudioControllerSpec`, `PipelineDashboardControllerSpec`, `JaiclawDefaultExceptionHandlerSpec`); outbound HTTP via `MockRestServiceServer` (5 specs), OkHttp `MockWebServer` (1), or Spock stubs of the JDK `HttpClient` (~8); the contract-spec pattern in `jaiclaw-tasks` (abstract `TaskStoreContractSpec` with JSON, H2, Postgres and Redis subclasses); Spock `@TempDir` in about 100 specs; no shared test-support module.

Conventions are documented in `CLAUDE.md` ("Testing"), `CONTRIBUTING.md`, `docs/dev/OAUTH-INTEGRATION-TESTS.md` and §12 of the bundled `jaiclaw-developer` skill (A). There is no `docs/dev/TESTING.md`. A global, non-repository `spock-framework` Claude Code skill covers Spock 1.3/2.x mechanics but not Spring test slices, Testcontainers, `MockMvcTester`, Failsafe or Boot 4 (A).

## 4. Fit matrix

| Skill topic | JaiClaw today | Verdict |
|---|---|---|
| Detect versions first, do not upgrade implicitly | Matches the repo's rule against overriding Boot-managed versions | **Adopt as is** |
| Test ordering: happy path, edge cases, errors | Not written down | **Adopt as is** |
| Failsafe binding gotcha | Failsafe bound only in the opt-in `integration-test` profile of `jaiclaw-identity` (`pom.xml:82-87`); no CI workflow runs it (V/A) — the exact "silently never runs" failure | **Adopt as is** (TST-02) |
| Boot 4 modular test starters | None used; 24 poms use `spring-boot-starter-test` (A) | **Adopt as is** for new modules |
| Context caching | Nested `TestApp` per spec defeats context reuse | **Adapt**: one `TestApp` per module |
| Test slices (`@WebMvcTest`, `@JsonTest`, `@RestClientTest`) | Never used; 9 controllers have no spec at all (§7) | **Adapt to Spock**: slices work under `spock-spring` with Spock mocks |
| `MockMvcTester` | Not used | **Adapt**: usable from Groovy, but its AssertJ chain duplicates Spock conditions; prefer MockMvc plus Spock `then:` |
| `RestTestClient` | 5 specs use `TestRestTemplate`, deprecated in Boot 4 | **Adapt** (TST-05) |
| Testcontainers `@ServiceConnection` | Three specs in `jaiclaw-tasks` start containers by hand with no Docker-availability guard (V: `JdbcPostgresTaskStoreContractSpec`, `RedisTaskStoreContractSpec`, `RedisTaskStoreProviderSpec`) | **Adapt** (TST-04) |
| JUnit `@Test`, `@DisplayName` | Spock feature names already describe intent | **Reject** |
| AssertJ | 0 uses; Spock power assertions cover it | **Reject** |
| Mockito, `@MockitoBean` | 0 uses; Spock `Mock()` and `@SpringBean` cover it | **Reject** |
| Instancio | Records plus the reflective `rec(Type, [...])` helper suffice | **Reject** |
| 80% JaCoCo target | Repo gate is 40% line coverage in 10 opt-in modules (`pom.xml:1117`) and CI never enforces it | **Reject the number; fix enforcement first** (TST-01) |

## 5. Where a skill could live

| Home | Fit | Cost | Blockers |
|---|---|---|---|
| **Bundled runtime skill** (`core/jaiclaw-skills/src/main/resources/skills/`) | Weak. It is general Java test guidance, not a JaiClaw feature. | ~2.1K tokens on every request in apps using `allow-bundled: ["*"]` (`jaiclaw-cli`, `jaiclaw-gateway-app`, `jaiclaw-cron-manager-app`); ~20K if the references were inlined. The system prompt includes every loaded skill's full body; there is no lazy loading (A). | `SkillLoader` reads only `SKILL.md`, and `SkillDefinition` carries no path, so `references/` would never reach the model (A). The scanner rejects it (§6). No mechanism exists to attribute MIT content inside a bundled skill. |
| **Claude Code skill-pack for contributors** | **Best.** Claude Code loads `references/` on demand; `core/jaiclaw-ascii-render/skill-pack` already ships a sibling reference file (A). | Only loaded when triggered. | `.claude/` is gitignored, so share it through a skill-pack (marketplace and plugin JSON), ideally the `jaiclaw-skills-marketplace` repository proposed in the split guide (S4-02). Needs the Spock rewrite (Appendix A) and the MIT `LICENSE`. |
| **Workspace skill for end users** (`~/.jaiclaw/skills/`) | Optional. A JaiClaw agent on the CODING profile can write tests for a user's own Spring Boot app; there JUnit and Mockito are the right defaults. | Only in deployments that add it. | Same reference-loading limit as bundled skills; a trimmed single-file version would be needed. Not a JaiClaw deliverable. |

## 6. Security scan result

JaiClaw's own scanner (`core/jaiclaw-skills/skill-pack/.../SkillScan.java`), run over an unmodified copy of the upstream skill (V):

```
Verdict: REJECT (0 critical, 1 high, 0 medium, 13 low, 3 info)
[HIGH] prompt-injection  references/webmvctest.md:164
    > @AutoConfigureMockMvc(addFilters = false) // Skip security filters
```

- **The HIGH is a false positive.** The instruction-override pattern (`SkillSecurityScanner.java:143`, `(bypass|disable|skip|...)\s+...(security|...|filters?)`) matches a Java comment inside a fenced code sample. The scanner does not distinguish code samples from instructions to the model.
- **The LOWs** are HTML comments inside XML code samples (`<!-- For WebMvc tests -->`) and a "network command without a visible URL" heuristic firing on HTTP-testing prose. **INFO**: outbound hosts `docs.spring.io`, `www.instancio.org`, `api.weather.com`, `api.example.com` — all expected for documentation.
- **Consequences.** With the default policy (`jaiclaw.skills.security.mode=block`, `block-at=high`), `SkillLoader` would refuse the skill from disk, and `BundledSkillsSecuritySpec` would fail if it were bundled.
- **Fixes (P).** In JaiClaw's copy, reword the comment (for example `// no servlet filters in this slice`). Separately, consider teaching the scanner to down-rank instruction-override phrases that appear as Java or Groovy comments inside fenced code, keeping the finding as MEDIUM rather than HIGH. The scanner behaved as designed: a human should still read third-party skills before trusting them.
- The Spock-adapted draft in Appendix A scans as **PASS** (0 critical, 0 high, 0 medium, 3 low) (V).

## 7. Gaps in JaiClaw's own testing that the skill surfaced

| ID | Pri | Gap (evidence) | Proposal | Hardening guide link |
|---|---|---|---|---|
| TST-01 | P1 | JaCoCo `check` (40% line, `pom.xml:1117`) runs only at `verify`; `coverage.yml` runs `test jacoco:report ... \|\| true` on 5 modules and can never fail; `unit-tests.yml` and `build.yml` stop at `test` (V). The gate still breaks local `install` runs such as `quickstart.sh` (A). Docs disagree on the target (A: "≥50%" in `docs/spring-boot-4-upgrade/08-execution-plan.md`). | Pick one number per module tier, enforce it in CI with `verify` on the opt-in modules, and make quickstart pass `-Djacoco.skip=true` explicitly. | GOV-01 (release evidence) |
| TST-02 | P1 | Failsafe ITs in `jaiclaw-identity` run only under `-Pintegration-test`, which no workflow uses (V/A). | Either add a nightly job running that profile, or rename the three ITs to `*Spec` so surefire runs them (they use an in-process JDK `HttpServer`, so they are fast). | RT-02 evidence |
| TST-03 | P0 | No spec for 9 controllers (V): `GdprController`, `McpController`, `WebhookController`, `PipelineDeploymentController`, `PipelineRenderController`, `PipelineEventController`, `ChannelLinkController`, `OAuthLoginController`, `HandshakeController` (11 including the others reported by the agent). | Start with `GdprController` and `McpController`: `@WebMvcTest` slice under `spock-spring`, asserting status codes, tenant scoping and authorization. | SEC-02 (isolation matrix), SEC-03 (admin routes) |
| TST-04 | P1 | Three Testcontainers specs in `jaiclaw-tasks` start containers manually with no Docker guard (V), so `./mvnw test` on that module needs Docker. | Add `@Requires({ DockerClientFactory.instance().isDockerAvailable() })` and move to a shared `@TestConfiguration` with `@ServiceConnection`. | SEC-02 (real storage paths) |
| TST-05 | P2 | 5 specs use `TestRestTemplate`, deprecated in Boot 4 (V). | Replace with `RestTestClient`. | — |
| TST-06 | P2 | No shared test-support module; the `rec()` record builder is copied privately in two Copilot specs (A). | Optional `jaiclaw-test-support` module (test-jar or test scope) for `rec()`, a reusable `TestApp`, and `MockOAuthServer`. | DEV-01 |
| TST-07 | P2 | No contributor testing guide; stale facts: `CLAUDE.md` says "900+ tests across 28+ modules" (actual 613 specs, ~4,679 features); `CLAUDE.md` says ~59 bundled skills and `docs/user/SKILLS.md` says 62 (actual 71) (A); the `jaiclaw-developer` skill describes `allow-bundled` as glob patterns, but matching is by exact name (A). | Add `docs/dev/TESTING.md` derived from Appendix A and correct the stale numbers. | DEV-01 |

## 8. Recommendation and next steps

1. **Contributor skill (P).** Create `jaiclaw-spring-testing` as a Claude Code skill in a skill-pack: Appendix A as `SKILL.md`; the 15 upstream reference files copied unchanged under `references/upstream/` (with the one comment reworded, §6); the upstream MIT `LICENSE` beside them; and a `NOTICE` entry at the pack root. The natural home is the `jaiclaw-skills-marketplace` repository proposed in the split guide (S4-02); until that exists, add a plugin to `core/jaiclaw-skills/skill-pack/`. Run `SkillScan.java` on the result before publishing.
2. **Test-suite work (P).** TST-03 first (security-relevant controllers without tests), then TST-01 and TST-04, then TST-02, TST-05, TST-07, and TST-06 if helpful. Each ticket follows the hardening guide's §12 fields.
3. **Do not bundle** the skill into `jaiclaw-skills`. Revisit only if JaiClaw gains lazy or on-demand skill loading, which would also cut the ~58K tokens the 71 bundled skills cost today when `allow-bundled` is `["*"]` (A).
4. **Optional scanner improvement (P)**: code-fence awareness for instruction-override phrases, with a regression spec using the upstream line as its fixture.

## Appendix A — draft `SKILL.md` (Spock-adapted)

Scanned with `SkillScan.java`: **PASS** (0 critical, 0 high, 0 medium, 3 low). Intended path: `<skill-pack>/plugins/jaiclaw-testing/skills/jaiclaw-spring-testing/SKILL.md`, with upstream files in `references/upstream/`.

````markdown
---
name: jaiclaw-spring-testing
description: "Write and review Spock tests for JaiClaw modules on Spring Boot 4: auto-configurations, controllers, HTTP clients, and stores, choosing the narrowest Spring test slice."
version: 0.1.0
---

# JaiClaw Spring testing

JaiClaw tests are **Spock specifications**, not JUnit classes. Use the Spring
testing patterns below, expressed as Spock. The upstream reference files in
`references/upstream/` are written for JUnit, AssertJ and Mockito: read them for
the Spring mechanics (slices, MockMvc, Testcontainers wiring) and translate the
assertions and mocks into Spock.

## Detect first

Read the module's `pom.xml` and the root `pom.xml` before writing a test. Do not
add or upgrade test dependencies unless the task asks for it.

- Spring Boot 4.1, Spring Framework 7, Spock `2.5-groovy-5.0`, Groovy 5.x. Stay on
  Groovy 5: Groovy 6 compiles arrow `switch` as statements and changes how
  `expect:`/`then:` blocks evaluate.
- Surefire runs `**/*Spec.java` and `**/*Test.java` (root pom). A spec must end in
  `Spec`. Files named `*IT` run only where Failsafe is bound (today: the
  `integration-test` profile of `jaiclaw-identity`).
- Spring-aware specs need `spock-spring` plus `spring-boot-starter-test` (or the
  narrower `spring-boot-test` / `spring-test`) in test scope. Mocking concrete
  classes needs `byte-buddy` and `objenesis`.
- Run offline after the first build: `./mvnw test -pl :<artifactId> -o`.

## Which kind of test?

| What you are testing | Use | Notes |
|---|---|---|
| Plain logic, records, parsers, policies | Plain `Specification`, Spock `Mock()`/`Stub()` | Most JaiClaw specs. Use `where:` tables for input matrices. |
| An auto-configuration class | `ApplicationContextRunner` (or `WebApplicationContextRunner`) | Assert beans, conditions and property binding without starting an app. |
| A REST controller's own logic | `new Controller(collaborators)` and assert the `ResponseEntity` | Fastest; no HTTP semantics. |
| A controller's HTTP contract (status, headers, JSON, validation, exception mapping, security) | `@WebMvcTest(XController)` with `spock-spring`; collaborators as Spock mocks registered through a `@TestConfiguration` or `@SpringBean` | Use the narrowest slice that proves the behaviour. Standalone `MockMvcBuilders.standaloneSetup` is fine when no Spring wiring matters. |
| JSON shape of a record or DTO | `@JsonTest` with `JacksonTester`, or the app's mapper in a plain spec | Golden files under `src/test/resources` for contracts. |
| An outbound REST client built on `RestClient.Builder` | `MockRestServiceServer` | For JDK `HttpClient` code, stub `HttpClient`/`HttpResponse` with Spock, or use OkHttp `MockWebServer`. |
| A store with several backends | An abstract contract spec plus one subclass per backend | Model: `TaskStoreContractSpec` in `jaiclaw-tasks`. |
| A store against a real database or Redis | Testcontainers 2.x, preferably through `@ServiceConnection` in a `@TestConfiguration` | Guard with `@Requires({ DockerClientFactory.instance().isDockerAvailable() })` so `mvn test` works without Docker. |
| JSON-file stores | Spock `@TempDir` | Never write into the working tree. |
| Full HTTP round trip | `@SpringBootTest(webEnvironment = RANDOM_PORT)` with `RestTestClient` | `TestRestTemplate` is deprecated in Boot 4. Reuse one small `TestApp` per module so contexts are cached. |

## Spock translations of the upstream patterns

| Upstream (JUnit) | In a JaiClaw spec |
|---|---|
| `@Test void shouldX()` with `@DisplayName` | `def "does X when Y"()` |
| `@MockitoBean Foo foo` | `@SpringBean Foo foo = Mock()` (spock-spring), or a `@TestConfiguration` bean returning a Spock mock created with `DetachedMockFactory` |
| `given(foo.bar()).willReturn(x)` | `foo.bar() >> x` in `given:` or `setup:` |
| `verify(foo).bar(1)` | `1 * foo.bar(1)` in `then:` |
| `assertThat(x).isEqualTo(y)` | `x == y` in `then:` or `expect:` |
| `assertThrows(E.class, ...)` | `thrown(E)` |
| `@ParameterizedTest` | `where:` data table |
| Instancio random objects | Construct records directly; for large generated records use the reflective `rec(Type, [component: value])` helper pattern |

## Ordering and scope

Write the main scenario first, then alternative valid paths and edge cases,
then error paths. Prefer meaningful conditions over line coverage. The JaCoCo
gate in modules that opt in is 40% line coverage at `verify`.

## JaiClaw gotchas

- Spock 2.5 throws when an interaction is declared against a `null` mock and
  keeps interactions active in `cleanup:`.
- Overloaded methods that differ only in return type can make Spock mock
  matching non-deterministic; stub the exact signature.
- Records generated by third-party SDKs gain components in patch releases;
  build them by component name, never positionally.
- Multi-tenant code: assert tenant isolation explicitly (two tenants,
  overlapping ids). Use `TenantGuard`, never `TenantContextHolder`, in code
  under test.
- Never write into `.jaiclaw` or the user's home in a spec; use `@TempDir`.

## References

- `references/upstream/` holds the unmodified upstream reference files
  (test slices, MockMvc and MockMvcTester, RestTestClient, RestClientTest,
  Testcontainers, Failsafe, context caching, Boot 4 changes). They are JUnit
  based; translate as above.
- Upstream: github/awesome-copilot, `skills/spring-boot-testing`, MIT licence.
  Keep `LICENSE` and the attribution line when copying or modifying.
````

## Appendix B — evidence and commands

- Upstream download: `gh api repos/github/awesome-copilot/contents/skills/spring-boot-testing` (SKILL.md 8,503 bytes; 15 reference files).
- Scanner: `jbang core/jaiclaw-skills/skill-pack/plugins/skill-security/skills/skill-security-scan/scripts/SkillScan.java <dir>`; upstream copy exit code 2 (REJECT), Appendix A draft exit code 0 (PASS).
- Counts at `1fcdd028`: `git ls-files '*Spec.groovy' | wc -l` → 613; feature methods via `grep -hE '^\s*def "'` → 4,679; zero-hit greps for `org.assertj`, `org.mockito`, `@MockitoBean`, `@MockBean`, `@SpringBean`, `@WebMvcTest`, `@WebFluxTest`, `@DataJpaTest`, `@RestClientTest`, `@JsonTest`, `MockMvcTester`, `RestTestClient`, `@ServiceConnection` across test sources.
- Gates: surefire includes `pom.xml:974-975`; JaCoCo minimum `pom.xml:1117`; `.github/workflows/coverage.yml:49-50` (`|| true`); Failsafe `extensions/jaiclaw-identity/pom.xml:82-87`.
- Scanner pattern: `core/jaiclaw-skills/src/main/java/io/jaiclaw/skills/security/SkillSecurityScanner.java:143`.
