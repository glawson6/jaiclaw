# Version History

This document tracks notable changes between JaiClaw releases.

## 2.0.0 (2026-12-30)

**Where:** TapTech Nexus, `https://tooling.taptech.net/repository/maven-releases/`, plus the
`jaiclaw-cli` image `tooling.taptech.net:5000/jaiclaw-cli:2.0.0`. **Maven Central: pending.**
Central blocked the upload because the `io.jaiclaw` namespace is over its monthly
file-count limit; the same tag is published there once Sonatype raises it. Until then add
the Nexus `<repository>` (and `<pluginRepository>` for `jaiclaw-maven-plugin`), as shown in the
root README.

A major version: secure-by-default behaviour changes and removed public constructors.
Every change and its opt-out: [`docs/MIGRATION-2.0.md`](../MIGRATION-2.0.md). Release notes:
[`releases/release-2.0.0.md`](../../releases/release-2.0.0.md).

- The default tool profile is `MINIMAL`, and the request profile is enforced. Neither held
  before 2.0.0.
- `shell_exec` without a shell, kubectl read-only, `jaiclaw-security` in the starter,
  webhook verification on, cron-manager jobs capped at `MESSAGING`.
- `jaiclaw.security.jwt.*` and `role-mapping.*` bind on Spring Boot 4. Before 2.0.0 they
  were silently ignored.
- New modules: `jaiclaw-mcp-client`, `jaiclaw-calendar-api`, `jaiclaw-reminders` (+ starter),
  `jaiclaw-channel-macos`.
- Not published from 2.0.0: the examples and the runnable apps (`jaiclaw-gateway-app`,
  `jaiclaw-shell`, `jaiclaw-cron-manager-app`).
- Spring Boot 4.1.4, Spring AI 2.0.4, Embabel 1.5.6, Spring Cloud 2025.1.6, Spring Shell 4.0.4.

## 1.4.0 (2026-11-30)

### Default tool profile — flip deferred to 2.0.0

`jaiclaw.security.default-tool-profile` **still defaults to `FULL`.** The flip
to `MINIMAL` promised since 1.2.0 was implemented and verified for 1.4.0, then
held back so this release is additive; it is the first item for 2.0.0. Set
`default-tool-profile: MINIMAL` explicitly now — the read-only working set is
usable since 1.3.0 and the startup warning stops once the property is set.

> **Done in 2.0.0:** the default is now `MINIMAL`, and the request profile now
> bounds the agent's tool set. Set `default-tool-profile: FULL` explicitly to
> keep the 1.4.x behaviour — see [SECURITY.md](../../SECURITY.md).

### Skill security scanning

Every `SKILL.md` — bundled, workspace, learned — passes through
`SkillSecurityScanner` before it reaches the model; HIGH/CRITICAL findings
refuse the skill by default (`jaiclaw.skills.security.mode`). The same scanner
is the `skill_scan` agent tool and a Claude Code skill-pack (JBang). It finds
what a reader cannot see: invisible Unicode, hidden markup, injected
instructions, beacons, exfiltration, pipe-to-shell installs, encoded payloads,
embedded credentials.

### Dependencies and security

Spring Boot 4.1.3 (Spring Security 7.1.3 — five CVEs published 2026-11-19),
Embabel 1.5.4, jinjava 2.8.5 pinned (Embabel's 2.8.3 bundled an unrelocated
jsoup 1.15.3 with two 2026 CVEs), Guava 33.8.0, org.json 20260814, jsoup 1.24.1,
jline-reader 3.30.15, Groovy 5.1.3, Playwright 1.65.1, Copilot SDK 1.0.34, LINE
SDK 10.2.0, Studio frontend on js-yaml 4.3.2 / Vite 8 / Vitest 5 / Node 22
(`npm audit` 0). Spring AI held at 2.0.1: 2.0.3 fixes 13 CVEs but moves the
Anthropic SDK to 2.75, the family that broke Embabel behind an
Anthropic-compatible proxy at 2.72 — pending the e2e trial.

### Breaking changes

- Skills with HIGH+ scan findings are refused at load time.
- `SkillsProperties` gained a fourth component (`security`).

See [`releases/release-1.4.0.md`](../../releases/release-1.4.0.md).

## 1.3.1 (2026-10-26)

### Dependency refresh

No JaiClaw API, configuration key or runtime behaviour changes. Spring Boot
4.1.2, Spring Cloud 2025.1.4 (Spring AI held at 2.0.1 — 2.0.2 breaks Embabel
against Anthropic-compatible proxies); Apache Camel 4.23.0 LTS (pins the
same Boot 4.1 / Spring AI 2.0 line); Spock 2.5 / Groovy 5.0.8; fabric8
kubernetes-client 8.0.0 (Jackson 3, Vert.x 5 transport); Drools 10.2.0;
Testcontainers 2.0.5 + testcontainers-redis 3.0.0 (test scope); GitHub Copilot
SDK 1.0.23; JJWT 0.13.0; build plugins (surefire 3.6.0, compiler 3.16.0,
jacoco 0.8.15, JKube 1.20.0, central-publishing 0.12.0 with
`waitUntil=validated`). `quickstart.sh` / `start.sh` now derive the version from
`pom.xml` instead of a `0.1.0-SNAPSHOT` literal. Full table and the Camel 4.23
behaviour notes in [`releases/release-1.3.1.md`](../../releases/release-1.3.1.md).

### Breaking changes

None. The `default-tool-profile` flip to `MINIMAL` remains scheduled for 1.4.0 *(since moved to 2.0.0 — built for 1.4.0 and held back; see the 1.4.0 entry above)*.

## 1.3.0 (2026-10-07)

### SOC 2 readiness

An adopter asked whether JaiClaw is "SOC 2 compliant." It cannot be — SOC 2 is a
CPA attestation about **an organisation's** controls, not a property of a Maven
artifact. What 1.3.0 adds is the opt-in profile that assembles the technical
controls an auditor asks for, plus the document that maps them:

```yaml
jaiclaw:
  compliance:
    profile: soc2
    encryption:
      key: ${JAICLAW_ENCRYPTION_KEY}   # 32 bytes, hex or base64
```

| Control | Effective flag | Criterion |
|---|---|---|
| Tamper-evident audit chain | `audit-hash-chain` | CC7.2 |
| Encryption at rest | `encrypt-at-rest` | C1.1 |
| Least-privilege tool default | `jaiclaw.security.default-tool-profile: MINIMAL` | CC6.1 |
| Rate limiting | `jaiclaw.security.rate-limit.enabled: true` | CC6.6 |
| TLS required at startup | `require-https` | CC6.7 |
| LLM-call auditing | `audit-chat-client` | CC7.2 |

**The default is unchanged and stays that way** — `profile=none` loads zero
compliance beans. The two `jaiclaw.security.*` properties are set only when the
operator has not set them.

At-rest encryption is now auto-wired: `EncryptionKeyResolver` reads the key
through the core `SecretsProvider` SPI and builds the first framework-supplied
`FieldEncryptor`, which `EncryptionBeanPostProcessor` uses to decorate
`AuditLogger` and `TranscriptStore`. Before 1.3.0 those decorators existed but
nothing wired them. Startup aborts if `encrypt-at-rest` is on with no resolvable
key — running unencrypted while an operator believes otherwise is the worst
outcome available.

Two limits are stated plainly in [`docs/compliance/soc2.md`](../compliance/soc2.md)
rather than glossed: the hash chain does **not** detect truncation (replay has no
persisted head to compare against), and prompt redaction is **not** claimed as a
control because `PromptRedactor` has no framework call sites.

See [`docs/compliance/soc2.md`](../compliance/soc2.md) for the full mapping and
[COMPLIANCE-HOWTO.md § Path D](COMPLIANCE-HOWTO.md) for the runbook.

### Fail-closed security controls

Four controls existed but could not be reached; three silently did nothing. The
pattern throughout: a security control that **cannot** be performed now refuses,
where it previously proceeded.

**Tool approval no longer fails open.** `ExplicitToolLoop` gated on
`approvalRequired && approvalHandler != null`, so a deployment with no
`ToolApprovalHandler` executed approval-required tools with no gate at all.
Headless deployments register no handler by default, which made `PROMPT_ALWAYS`
*looser* than `DENY`. An approval that cannot be obtained is now a denial.

**Approval over chat** — the first handler that uses the SPI's async contract;
both shipped console handlers block on `readLine()` and are inert without a TTY.
Text replies, not buttons, because the Telegram adapter has no `reply_markup`
support and drops `callback_query` updates. Every request carries a short code
the approver must quote back (`yes K7Q4`), so an answer is bound to the question
it was read against; `user-id` restricts who in the conversation may answer.

```yaml
jaiclaw:
  approval:
    chat:
      enabled: true
      approvers:
        - channel-id: telegram
          account-id: ${TELEGRAM_ACCOUNT_ID}
          peer-id: "9001"
          user-id: "9001"           # recommended; required for group chats
  agent:
    agents:
      default:
        tool-loop:
          mode: explicit            # required — approval only runs here
          approval-floors:
            rebootDevice: PROMPT_ALWAYS
          approval:
            auto-approve: false     # master switch; DENY floors still win
            default-timeout: 5m
            on-timeout: deny        # deny (default) | approve
            tools:
              rebootDevice: { timeout: 2m }
```

The question goes to the **configured approver**, never whoever triggered the
run. `on-timeout` defaults to `deny` at every level — auto-approval on silence
never arrives by inheritance or omission.

**Webhook signature verification.** Discord verified *nothing* while still
answering its PING challenge, so the endpoint passed Discord's setup check and
accepted forged interactions. Slack and Telegram skipped verification entirely
when their secret was blank, **even with the verify flag on** — the likely state
for anyone who enabled `security-hardened` and stopped there, since the profile
sets the flag but cannot set the secret. All three now reject. LINE's
signature compare is constant-time.

**Audit-chain verification runs.** `verifyChain()` had zero callers: the chain
was maintained on every write and never read. `AuditChainVerifier` runs it per
tenant on `jaiclaw.compliance.audit.verify.interval` (daily by default).

**The estop actuator endpoint is off by default** and its write operation is
role-guarded. A blank role **denies** — unlike the admin controllers, whose
blank-is-allow-all default `SECURITY.md` lists as a weakness. Enabling it under
`security.mode=none` without a role refuses to start, because that chain is
`permitAll`. `bin/jaiclaw pause` is unaffected.

**1Password lookups are cached.** `SecretsPropertySource` answers every property
lookup the app makes, and each **miss** cost an `op read` subprocess — misses
being the common case, since most properties are not secrets. Misses are cached
too; `SecretsProvider.refresh()` is the rotation hook. A missing `op` binary is
now reported at startup instead of producing silently unresolved `${...}`.

### Tool profiles are usable — and the flip moved to 1.4.0

`MINIMAL` previously granted one tool. `WEBHOOK_SAFE` granted **nothing**: no
tool carried the tag, so the webhook clamp was a no-op despite the enum
documenting what it should allow. Read-only tools are now tagged — `file_read`,
`web_search`, `web_fetch`, ASCII rendering, read-only task and wiki tools —
while writers and executors stay out.

> **`jaiclaw.security.default-tool-profile` still defaults to `FULL`.** 1.2.0's
> notes said this flips to `MINIMAL` in 1.3.0; **it now flips in 1.4.0.**
> Flipping it here would have removed **7 of the 8 default built-ins**, because
> `ToolDefinition`'s convenience constructors default the tag set to
> `Set.of(FULL)` — most tools were FULL-only by accident, not by decision.
> 1.3.0 makes `MINIMAL` worth having first.
>
> **Set the property explicitly now.** `MINIMAL` is viable today, and the
> startup warning now fires only when the value is *unset*, so a deliberate
> choice silences it (it previously tested the value, making it unsilenceable).

### Breaking changes

- Approval requirements with no handler now **deny** rather than execute. Only
  affects configurations where the control never worked; `requireApproval`
  defaults to `false`.
- Webhook verification **rejects** when its secret is missing. If you enabled
  `security-hardened` without setting secrets, inbound webhooks start failing —
  which is the point.
- `ToolProfileHolder.getOrDefault()` removed (deprecated `forRemoval` in 1.2.0).
  Use `getOrDefault(ToolProfile)`.
- The estop actuator endpoint is off by default.

See [`releases/release-1.3.0.md`](../../releases/release-1.3.0.md) for the full
account, including known limitations.

## 1.2.0 (released 2026-09-18)

The **security and identity** release. Published to **Maven Central**:

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>io.jaiclaw</groupId>
      <artifactId>jaiclaw-bom</artifactId>
      <version>1.2.0</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>
```

### Two critical fixes

- **Tenant context could be set from an unverified JWT.** `JwtTenantResolver`
  scraped the tenant claim out of a base64 payload without checking the
  signature, and was auto-wired into the chain that `/api/chat`, `/mcp/*` and
  `/v1/chat/completions` all consult. In the **default `api-key` mode** no
  JWT-validating filter exists at all, so an attacker needed only to *omit* a
  valid signature. Removed; tenancy now comes from the validated principal.
- **Tool authorization failed open.** `ToolProfileHolder.getOrDefault()`
  returned `FULL` when unset — which was every request in api-key mode, every
  channel message, and the `permitAll` `/webhook/**` path. Agents ran with
  shell, filesystem and browser access.

### New

- **`jaiclaw-security-oidc`** — OAuth 2.0 / OIDC resource server
  (`jaiclaw.security.mode=oidc`). Provider-agnostic: Logto, Keycloak, Okta,
  Auth0, Entra ID by configuration alone. Opt-in; not pulled by the starter.
- **API key store** — `jaiclaw.security.api-keys[]` binds a key to exactly one
  tenant and one role, with constant-time lookup.
- **OAuth discovery for MCP clients** — RFC 9728 metadata plus the
  `WWW-Authenticate` pointer that makes it discoverable.
- **Verified channel identity** — a PKCE ceremony proving a channel user
  controls an external identity, so tenancy can derive from the *person*
  rather than the bot.

### Breaking changes

- `jaiclaw.security.mode=api-key` + `jaiclaw.tenant.mode=multi` now **requires
  a tenant header** (401 when absent, 403 on mismatch). Single-tenant
  deployments are unaffected.
- `JwtTenantResolver` removed.
- `ToolProfileHolder.getOrDefault()` deprecated —
  `jaiclaw.security.default-tool-profile` defaults to `FULL` in 1.2.0 and
  **becomes `MINIMAL` in 1.3.0**. Set it explicitly now.

### Also fixed

- **46 auto-configuration registrations were missing from git** — a bare
  `META-INF/` ignore rule swallowed them, so on a fresh clone
  `jaiclaw-security`'s auto-config never registered at all.
- **14 modules were missing from the BOM**, including the new OIDC module.
- Non-interactive CLI commands ignored their arguments
  (`jaiclaw chat "hello"` started a REPL).

See [`releases/release-1.2.0.md`](../../releases/release-1.2.0.md) for the full
catalogue.

## 1.1.0 (released 2026-08-13)

Published to **Maven Central** — first Central publish since 0.9.3, unblocked by the Embabel `1.5.0` GA on Central (2026-08-11). No `<repositories>` block, no snapshot repos, no credentials — the BOM import is all adopters need:

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>io.jaiclaw</groupId>
      <artifactId>jaiclaw-bom</artifactId>
      <version>1.1.0</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>
```

The same 1.1.0 artifacts are mirrored on **TapTech Nexus** (`https://tooling.taptech.net/repository/maven-releases/`); adopters already wired for Nexus can keep pointing there.

See [`releases/release-1.1.0.md`](../../releases/release-1.1.0.md) for the full change catalogue.

### Highlights

- **Embabel `1.5.0` GA on Maven Central** — the Boot-4 stack (Spring Boot 4.1.0 + Spring AI 2.0.0 GA + Spring 7.0.8 + Kotlin 2.2.21 + Jackson 3.1.4) resolves cleanly from Central.
- **New `glyph` scene element in `jaiclaw-ascii-render`** — first-class status glyphs (`ok`, `fail`, `warn`, `info`, `arrow`, `bullet`, `star`, `pending`, `question`, plus aliases). Custom-glyph SPI (`GlyphContribution` bean) + optional `AnsiPalette` post-render colorizer. Full docs at `core/jaiclaw-ascii-render/skill-pack/plugins/ascii-rendering/skills/ascii-rendering/GLYPHS.md`.
- **New "How to Build an AI Agent" doc set** — `docs/user/WHAT-IS-AGENTIC-AI.md` + `docs/user/BUILDING-AGENTS.md` + `docs/user/agent-diagrams/*`.
- **MCP design-patterns doc** — `docs/user/features/mcp-design-patterns.md` catalogues five reusable JaiClaw MCP shapes.
- **GitHub actionable slash-command dispatcher** in `jaiclaw-cli-github`.
- **Overload-ambiguity fix in `github_comment` tool** — `GHIssue.comment(String)` in `github-api 1.330` has two `public` overloads (`void` vs. `GHIssueComment`) with identical erased signatures. Extracted the ambiguous call into `protected postComment(GHIssue, String)` so tests mock the unambiguous helper via `Spy`. 10/10 isolated runs green after the fix.

### No breaking changes

All Highlights are additive. Adopters on 1.0.0 upgrade by bumping the BOM version — nothing else.

### Dependency deltas (vs 1.0.0)

| Component | 1.0.0 | 1.1.0 |
|---|---|---|
| Embabel Agent | Boot-4 SNAPSHOT line | **1.5.0 GA on Maven Central** |
| Everything else | see below | unchanged |

---

## 1.0.0 (released 2026-07-25)

Published to TapTech's Nexus at
`https://tooling.taptech.net/repository/maven-releases/`. **Not on
Maven Central yet** — 1.0.0 carries `embabel-agent:2.0.0-SNAPSHOT`
transitively; Central rejects SNAPSHOT deps in release artifacts.
First Central publication follows Embabel 2.0.0 GA to Central (see
[docs/spring-boot-4-upgrade/02-embabel-gate.md](../spring-boot-4-upgrade/02-embabel-gate.md)).

Adopters wire the taptech-releases repo + the embabel-snapshots repo
(for the Embabel transitive) alongside the BOM import — no
credentials needed for reads:

```xml
<repositories>
  <repository>
    <id>taptech-releases</id>
    <url>https://tooling.taptech.net/repository/maven-releases/</url>
    <releases><enabled>true</enabled></releases>
    <snapshots><enabled>false</enabled></snapshots>
  </repository>
  <repository>
    <id>embabel-snapshots</id>
    <url>https://repo.embabel.com/artifactory/libs-snapshot</url>
    <snapshots><enabled>true</enabled></snapshots>
    <releases><enabled>false</enabled></releases>
  </repository>
</repositories>

<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>io.jaiclaw</groupId>
      <artifactId>jaiclaw-bom</artifactId>
      <version>1.0.0</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>
```

See [`releases/release-1.0.0.md`](../../releases/release-1.0.0.md) for
the full release notes and
[`releases/uat-1.0.0.md`](../../releases/uat-1.0.0.md) for the
pre-release UAT sweep verification.

### Stack upgrade

| Component | 0.9.x | 1.0.0 |
|---|---|---|
| Spring Boot | 3.5.16 | **4.1.0** |
| Spring Framework | 6.2.x | **7.0.8** |
| Spring AI | 1.1.7 | **2.0.0** |
| Spring Shell | 3.4.2 | **4.0.2** |
| Spring Cloud | 2024.x | **2025.1.2** |
| Embabel Agent | 0.5.0 | **2.0.0-SNAPSHOT** |
| Apache Camel | 4.18.2 | **4.21.0** |
| Jackson | `com.fasterxml.jackson.*` 2.x | **`tools.jackson.*` 3.x** |
| Groovy (tests) | 4.0.x | **5.0.7** |
| Spock | 2.3-groovy-4.0 | **2.4-groovy-5.0** |
| JKube | 1.18.x | **1.19.0** |
| Tomcat | 10.1 pin | **11 (Boot 4 default)** |
| Java | 21 | 21 |

### Breaking changes (Boot 4 stack)

- **Spring AI 2.0 property renames** — `spring.ai.*.chat.options.model` → `spring.ai.*.chat.model` (44 YAML files rewritten). The `.options.` segment is gone across all Spring AI providers.
- **Jackson 3 namespace** — every `com.fasterxml.jackson.*` import moves to `tools.jackson.*`. Custom serializers ported. `FAIL_ON_NULL_FOR_PRIMITIVES` default flipped and must be explicitly disabled where old behavior is required (fixed in `PipelineYamlParser`).
- **Spring Shell 4 rewrite** — `@ShellComponent` / `@ShellMethod` / `@ShellOption` were removed at 4.0. Migrated to `@Command` / `@Option` across ~35 files. `jline-reader` is no longer a transitive dep — added explicitly in `jaiclaw-perplexity` + `jaiclaw-skill-creator`. Quarantined pending Shell-4 component-model re-implementation: `OnboardWizardOrchestrator` + 16 wizard step classes, `PromptCommands`, `JaiClawPromptProvider`, `JaiClawShellPromptAutoConfiguration`, `YamlConfigWriter`.
- **`RestTemplate` → `RestClient` across channel adapters** — Discord, Slack, Signal, SMS, Teams adapters now take an HTTP-abstraction interface primary constructor (`SignalHttpClient`, `SmsHttpClient`, `DiscordHttpClient`, `SlackHttpClient`, `TeamsHttpClient`). Legacy `(…, RestTemplate)` constructors kept with `@Deprecated(since="1.0.0", forRemoval=true)` — they'll be removed at 1.1.
- **Spring Boot starter renames** — `spring-boot-starter-web` → `spring-boot-starter-webmvc` across 42 poms per Boot 4.
- **`EnvironmentPostProcessor` package move** — `org.springframework.boot.env.EnvironmentPostProcessor` → `org.springframework.boot.EnvironmentPostProcessor` in the 3 EPP classes (Banner, Secrets, Compliance) + both `spring.factories` key names.
- **`RestClientCustomizer` package move** — `org.springframework.boot.web.client.RestClientCustomizer` → `org.springframework.boot.restclient.RestClientCustomizer` in `JaiClawHttpAutoConfiguration`. `jaiclaw-spring-boot-starter` picks up `spring-boot-restclient` runtime.
- **Removed Spring AI starters** — `spring-ai-starter-model-oci-genai` (removed at 2.0 GA), `spring-ai-starter-model-minimax` (removed at 2.0 GA). `spring-ai-starter-model-vertex-ai-gemini` renamed to `spring-ai-starter-model-google-genai`. The `jaiclaw-starter-oci-genai`, `jaiclaw-starter-minimax`, and `jaiclaw-starter-vertex-ai` wrapper modules were deleted. MiniMax adopters route via the anthropic starter with `spring.ai.anthropic.base-url=https://api.minimax.io/anthropic`.
- **Spring State Machine kanban engine removed** — `jaiclaw-kanban` now ships only the default `TaskStateEngine` graph engine (7 files + pom dep dropped). SPI is unchanged.
- **`commons-logging` explicit dep** — Boot 4 / Spring 7 removed the `spring-jcl` drop-in. `jaiclaw-cli` and any fat-JAR consumer now needs `commons-logging` on the runtime classpath (bumped to 1.3.5).

### New / verified

- **`jaiclaw-maven-plugin:scaffold` produces working Boot 4 / JaiClaw 1.0 projects + `jaiclaw-bom` Spring AI alignment** (`tools/jaiclaw-project-scaffolder`, `jaiclaw-maven-plugin`, `jaiclaw-bom`). Two bundled fixes surfaced in the 2026-07-24 e2e sweep Scenario 2 that made the scaffolder ship broken projects. **Fix 1 — version threading.** `PomGenerator` hardcoded Spring Boot parent `3.5.14` and `ProjectManifest.fromYamlMap` defaulted `jaiclawVersion` to `0.6.0-SNAPSHOT`, so scaffolded apps against a Boot 4.1 / JaiClaw 1.0 install pinned versions that didn't exist in the local repo. Fixed by threading both versions from the mojo: `ScaffoldMojo.jaiclawVersion` now declares `defaultValue = "${project.version}"` (Maven substitutes the reactor's own version at invocation time), and a new `springBootVersion` `@Parameter` defaults to `4.1.0` (bump when the framework moves to a new Boot line). `ProjectManifest` gains a `springBootVersion` record component + `withSpringBootVersion` wither + `spring-boot-version` manifest field, and its `fromYamlMap` default for both versions is now `null` (from `0.6.0-SNAPSHOT` for jaiclaw) — `validate()` fails fast at the end of the method with a targeted error message if the mojo didn't fill either. `PomGenerator.java:44` now reads `manifest.springBootVersion()` instead of the string literal, and the MCP tool provider (`ScaffoldMcpToolProvider`) applies matching defaults via a new `applyVersionDefaults` helper at both `scaffold_project` + `validate_manifest` call sites so the MCP surface keeps behaving. **Fix 2 — `jaiclaw-bom` Spring AI alignment.** With Fix 1 in place, scaffolded apps built cleanly but the first LLM call died with `NoSuchMethodError: HttpHeaders.addAll(MultiValueMap)`. Root cause: `jaiclaw-bom/pom.xml` pinned `spring-ai.version` at `1.1.7` while root pom pinned `2.0.0` — the BOM never got the Spring AI 2.0 bump. Spring AI 1.1.7 references `org.springframework.boot.autoconfigure.web.client.RestClientAutoConfiguration` which no longer exists in Boot 4, and the `HttpHeaders.addAll` overload it calls was removed. One-line BOM edit brings both in sync at `2.0.0`. **Fix 3 — `ANTHROPIC_BASE_URL` + `OPENAI_BASE_URL` placeholders in the scaffolded `application.yml`** (mirrors gateway-app's known-good shape). Adopters routing MiniMax / Azure / any Anthropic-compatible proxy no longer have to hand-edit the scaffolded yaml before the first run. **Testing**: PomGeneratorSpec 12→13 (new version-threading case), ApplicationYmlGeneratorSpec 8→10 (new anthropic + openai base-url cases), ProjectManifestSpec 20→21 (new null-versions rejection case), new ScaffoldMojoSpec 2/2 (fail-fast + happy-path threading using the same `@TempDir` + reflection-injection pattern as `AnalyzeMojoSpec`). Full scaffolder + plugin baseline 91/91 green. **Live verification**: scaffold → build → boot → `POST /api/chat` with MiniMax-routed Anthropic key → `{"content":"SCAFFOLD_VERIFY_OK"}` — the exact 2026-07-24 sweep Scenario 2 recipe minus the manual sed workaround. No `NoSuchMethodError` in the boot log.
- **`jaiclaw-web-errors-webflux` no longer crashes servlet-stack apps at boot** (`extensions/jaiclaw-web-errors-webflux`). Root cause: `JaiclawWebFluxErrorAutoConfiguration` gated on `@ConditionalOnClass(name = "org.springframework.web.server.WebExceptionHandler")` — a class present via `spring-web` on the servlet stack too (Spring 6 kept it available there). The autoconfig's `@Bean` method returns `JaiclawWebFluxErrorHandler`, which `implements ErrorWebExceptionHandler` from `spring-boot-webflux` — a class that is **not** on the servlet-stack classpath. Spring's `OnBeanCondition.getMethodReturnType` force-loaded the entire interface hierarchy while introspecting the bean method, dying with `NoClassDefFoundError: org/springframework/boot/webflux/error/ErrorWebExceptionHandler`. Fix: tighten the guard to `@ConditionalOnClass(name = "org.springframework.boot.webflux.error.ErrorWebExceptionHandler")` — same class the handler's return type actually implements, so the guard passing implies the introspection will succeed. Reactive-stack apps are unaffected (they already have `spring-boot-webflux` on the classpath). Servlet-stack apps that pulled the webflux jar transitively via `jaiclaw-spring-boot-starter` now boot cleanly with no `--spring.autoconfigure.exclude` workaround. Verified against the exact 2026-07-24 e2e sweep repro: `java -jar apps/jaiclaw-gateway-app/target/jaiclaw-gateway-app-*.jar --server.port=8080` (no exclude flag) — gateway binds port in 3s, no `NoClassDefFoundError` in the boot log. New Spock case `servlet-stack context without spring-boot-webflux does not load the autoconfig` in `JaiclawWebFluxErrorAutoConfigurationSpec` uses Boot's `FilteredClassLoader` to filter `ErrorWebExceptionHandler` and asserts the autoconfig is silently absent — first `FilteredClassLoader` test in the framework, sets a pattern for any future "missing-jar" autoconfig fixture. Module tests 10/10 green (7 in the autoconfig spec, up from 6). Starter pom edit to mark both `-mvc` + `-webflux` error-handler deps `<optional>true</optional>` was **deferred** — pre-flight check found no reactive-stack starter declares the webflux dep directly, so marking it optional would silently strip it from every consuming app. Annotation-only fix stands alone; the transitive-dep restructure is a separate ship.
- **New `render_response` framework tool + `RenderableTemplate` SPI + `object-rendering` skill** (`jaiclaw-ascii-render`, `jaiclaw-tools`, `jaiclaw-spring-boot-starter`). Ships the reusable version of what `jaiclaw-event-agent` spent multiple days iterating: a template registry + tool + profile helper + LLM-side fidelity rules that let apps render domain objects (event cards, task kanbans, ticket diffs, order summaries, …) as framed monospaced ASCII through reliable tool calls. **Five deliverables**: (1) `io.jaiclaw.asciirender.skill.RenderableTemplate` interface — 4-method SPI (`name`, `description`, `parameterNames`, `render`) that apps implement once per domain shape and register as Spring `@Bean`s. (2) `RenderableTemplateRegistry` — first-writer-wins by name, LinkedHashMap insertion order, WARN on collision + blank-name skip. (3) `RenderResponseTool` in `jaiclaw-tools/builtin/render/` extending `AbstractBuiltinTool`; builds its JSON schema dynamically from the registry's `names()` + `unionParameterNames()`; dispatches LLM calls to the right template; catches thrown exceptions and surfaces them as `ToolResult.Error` rather than crashing the tool call (matches the SPI's "should never throw" contract with a safety net). Logs entry/exit per call so operators can distinguish the three lookalike failure modes documented in the event-agent saga. (4) `SceneSpecHelpers.activeWidth(min, max)` — lifted from `jaiclaw-event-agent`, clamps the active `AsciiRenderProfiles.defaultProfile().width()` to the template's tolerances so `jaiclaw.ascii.default-profile: telegram_mobile` reroutes every registered template's layout with no code change. (5) `object-rendering` bundled skill at `core/jaiclaw-ascii-render/src/main/resources/skills/object-rendering/SKILL.md` with `alwaysInclude: true` frontmatter — auto-splices into every agent's system prompt when `jaiclaw-ascii-render` is on the classpath (which it is transitively via `jaiclaw-tools`). Ships the **four fidelity rules** (knowledge-gap framing, naming-as-forgery, byte-for-byte + no-strip-borders, verbatim-only reply) that make LLMs actually call the tool + paste output unchanged, plus the "what did NOT work" learnings (soft normative language, WRONG/RIGHT examples, listing the tool name repeatedly). New `RenderableTemplatesAutoConfiguration` in the starter (registered via `AutoConfiguration.imports`) wires the registry + tool from `ObjectProvider<RenderableTemplate>` beans; gated by `@ConditionalOnClass(RenderableTemplate.class)` + `@ConditionalOnProperty(jaiclaw.tools.render-response.enabled, matchIfMissing=true)`. Empty-registry case: schema has `enum: []` and the tool errors on every call with "no templates registered" — functionally identical to opt-out. **Testing**: 6 Spock cases in `RenderableTemplateRegistrySpec` + 4 in `SceneSpecHelpersSpec` + 4 in `RenderResponseToolSpec` (empty registry, dispatch, unknown template, template-throws safety net) + 6 in `RenderableTemplatesAutoConfigurationSpec` (metadata lock) + 1 in `ObjectRenderingSkillDiscoverySpec` (SkillLoader discovers the bundled skill from ascii-render's resources + carries all 4 fidelity rules). Ascii-render 127/127, tools 231/231, starter 79/79 — all green. Unblocks the migration path from `jaiclaw-event-agent`'s locally-forked `ResponseTemplate` + `ResponseTemplateRegistry` + `RenderResponseTool` + per-app fidelity rules — the app can drop ~200 LOC and every future rendering-fidelity bug becomes a framework bug fixed once.
- **Pipeline Studio stylesheet is now shadow-DOM-compatible + theme-aware + WCAG-AA** (`apps/jaiclaw-pipeline-studio`). Prior to this fix, `frontend/src/styles/app.css` had three overlapping problems: (1) `:root { --bg: … }` + `html, body, #root { height: 100vh; overflow: hidden; background: var(--bg) }` leaked into any host document that imported the CSS, flipping the outer SPA to dark and locking global scroll; (2) shadow-DOM adopters (using `react-shadow` to isolate the Studio) got invisible white-on-white rendering because `:root` matches nothing inside a shadow root and `html`/`body`/`#root` don't exist there; (3) the hardcoded dark palette had no path for adopters with a Light/Dark/System theme picker to make the Studio follow the outer theme. TapCRM hit all three while embedding the Studio at `/workflows/studio` in the clients SPA and had to maintain a locally-forked `studio.css`. Fix — the top ~90 lines of `app.css` (lines 30-235 untouched, all class-scoped): palette tokens now declared on `:host, :root` (both selectors coexist — `:root` for standalone dev + as-a-page mounts, `:host` for shadow-DOM); container reset on `:host, html, body, #root` uses `height: 100%` (not `100vh`) so shadow-host containers can size the Studio; `:host { display: block }` prevents the shadow host from collapsing to inline layout. Palette is now **light by default** with a dark override under `[data-theme='dark']` (targeting both `:host-context([data-theme='dark'])`, `[data-theme='dark'] :host`, and `:root[data-theme='dark']` so any placement works) + a `@media (prefers-color-scheme: dark)` fallback for browsers without an explicit theme. `--text-dim` bumped from `#94a3b8` (3.4:1 contrast on `--panel: #1e293b` — failed WCAG AA) to `#cbd5e1` in the dark palette (~7:1, passes AAA) and `#475569` in the light palette (~8.6:1 on `--panel: #f8fafc`). Skipped: renaming generic tokens to `--studio-*` prefix (Fix 3 from the issue) — breaking change for anyone already overriding `--accent` / `--bg`; deferred until an adopter reports a collision. New `test/styleContract.test.ts` (7 Vitest lock assertions) prevents regression — verifies the compound selectors are present, `100vh` doesn't reappear, both dark hooks exist, the WCAG-failing color doesn't reappear, `:host { display: block }` stays. Full Vitest 30/30 green (23 pre-existing + 7 new). Vite 6 production build clean (CSS bundle 19.67 KB → 20.29 KB for the new theme blocks). `@types/node` added at test-scope so the new spec's `fs.readFileSync` type-checks under `tsc --noEmit`. Java-side `PipelineStudioSpaAutoConfigurationSpec` (3 cases) stays green — untouched. **Adopter recipe** (per the deleted issue's verification section): TapCRM can now drop `taptech-web/apps/clients/src/pages/workflows/studio/styles/studio.css` and mount via `<react-shadow.div><style>{cssText}</style><StudioApp/></react-shadow.div>` with `<html data-theme='light'>` (or `dark`) on the outer host controlling the Studio's palette — no fork, no diverging theme.
- **Multi-provider ChatModel selection actually works** (`jaiclaw-spring-boot-starter`, `jaiclaw-examples/multi-provider-toggle`). Adopters shipping more than one Spring AI provider starter (e.g., `spring-ai-starter-model-openai` AND `spring-ai-starter-model-anthropic`) so they could flip providers at deploy time used to crash Spring Boot 4 at startup with `No qualifying bean of type ChatModel`. Root cause: Spring AI's provider auto-configs are gated with `@ConditionalOnProperty(name="spring.ai.model.chat", ..., matchIfMissing=true)` — with the property unset, all providers on the classpath try to register their `ChatModel` beans and the autowire tripped ambiguously. JaiClaw's `jaiclaw.agent.agents.<id>.llm.provider` config field encouraged this shape but the framework didn't bridge it. Fix: `LlmProviderBridgeEnvironmentPostProcessor` runs at env-post-process time (before any autoconfig fires) and injects `spring.ai.model.chat=<provider>` derived from the default-agent's `llm.provider` field — or, when the default agent doesn't set one, from the first non-null provider across `jaiclaw.agent.agents.*.llm.provider` (multi-agent fallback-scan). Never overrides an explicit `spring.ai.model.chat` setting. Fail-fast: if two or more Spring AI provider starters are detected on the classpath AND neither a selector nor a bridge source is available, throws `IllegalStateException` at boot with a targeted message naming both properties an operator can set — infinitely better than the downstream `No qualifying bean` mystery. Detects seven Spring AI starters (`openai`, `anthropic`, `ollama`, `google-genai`, `bedrock-converse`, `deepseek`, `mistralai`). **Four layers of testing**: 7 Spock unit cases against a stub classloader; 3 Spock integration cases that boot real Spring contexts with both starters on the classpath; a new fixture app at `jaiclaw-examples/multi-provider-toggle` (`MultiProviderToggleApp`) that boots + emits a `MPT-BOOT-OK selector=<x> chat-model-class=<fqn>` marker line + exits; and a new e2e-test Scenario 7 that drives the fixture through 4 sub-scenarios (bridge fires, fail-fast, explicit override, multi-agent fallback). All 72 starter specs green. Registered via `META-INF/spring.factories` at `Ordered.HIGHEST_PRECEDENCE + 20` (after `SecretsEnvironmentPostProcessor` so secret-backed provider names resolve first). Unblocks `jaiclaw-event-agent`'s multi-provider toggle — the app can drop the `@Bean(name="chatChatModel") @Primary @ConditionalOnProperty` workaround for the base "which starter fires" concern (the per-role qualifier pattern in `MultiModelConfig.java` remains for its own reason).
- **`CalendarProperties` YAML/env binding actually works** (silent P1 fix, same class of bug as the security-properties fix below). `taptech-platform-app` deploys with `JAICLAW_CALENDAR_PROVIDER=redis` in Kubernetes env vars and no `application.yml` override; the Redis calendar provider was silently substituted by the in-memory one, so calendar events lost durability across pod restarts with no warning in the boot log. Same root cause as the sibling `JaiClawSecurityProperties` fix: `CalendarProperties` had two public constructors (canonical 6-arg + no-arg default) and Boot 4's record binder heuristically picked the no-arg, dropping the whole record's yaml/env values. Same fix pattern: the no-arg constructors on both `CalendarProperties` and its nested `RedisConfig` are now `private`; programmatic callers use new `CalendarProperties.defaults()` / `RedisConfig.defaults()` static factories. Also `JaiClawCalendarAutoConfiguration`'s `Binder.get(...).bind(...).orElse(new CalendarProperties())` fallback is now `.orElse(CalendarProperties.defaults())`. Two new regression Spock cases in the new `CalendarPropertiesBindingSpec` (`jaiclaw.calendar.provider` round-trip + nested `jaiclaw.calendar.redis.init-tenants` round-trip) boot Spring's `Binder` against a `MapConfigurationPropertySource` and assert the yaml values survive to `props.provider()` / `props.redis().initTenants()`. Four test-only callers of the now-private no-arg (`CalendarEventValidatorSpec`, `CalendarToolsSpec`, `RedisCalendarProviderSpec`, `CalendarMcpToolProviderSpec`) migrated to `defaults()`. All 76 module specs green. Unblocks `taptech-platform-app` — the app can now rely on container env vars alone; no `application.yml` override needed. Second reference-impl of the CLAUDE.md "one public constructor per `@ConfigurationProperties` record" rule.
- **`JaiClawSecurityProperties` YAML binding actually works** (silent P1 fix). The `api-key-filter.skip-paths` feature added earlier in this cycle was **functionally dead when configured via YAML** — TapCRM discovered this in production trying `jaiclaw.security.api-key-filter.skip-paths: [/custom-bypass/**]` and finding every request still saw only the record defaults. Root cause: Spring Boot 4's `@ConfigurationProperties` record binder heuristically picked a delegating overload constructor instead of the `@ConstructorBinding`-annotated canonical one, and the delegate stuffed hardcoded defaults into fields it didn't take — nested `apiKeyFilter` / `rateLimit` records silently lost YAML values with no warning or exception. Fix: **every delegating overload constructor + every no-arg convenience constructor on `@ConfigurationProperties` records in this file is now `private`**, forcing the binder to the canonical form. Callers that need a programmatic default use a new `ApiKeyFilterProperties.defaults()` / `RateLimitProperties.defaults()` static factory — same pre-fix behavior, but not visible to the binder's overload-picking heuristic. Two new regression Spock cases (`yaml override of api-key-filter.skip-paths round-trips` + `yaml override of rate-limit.skip-paths round-trips`) boot Spring's `Binder` against a `MapConfigurationPropertySource` and assert the YAML value survives to `props.apiKeyFilter().skipPaths()` / `props.rateLimit().skipPaths()`. Two obsolete "backward-compat overload defaults" cases removed (their premise vanished with the private-overload change). All 88 module specs green. Repo-wide grep confirms zero external callers of the now-private overloads — the affected downstream apps (TapCRM) construct the record via `@Autowired`, never directly. Unblocks TapCRM's `AgentSecurityConfig.java:161` — the hardcoded skip-path list can be dropped in favor of `jaiclawSecurityProperties.apiKeyFilter().skipPaths()` on the next TapCRM release.
- **Two Pipeline Studio UAT fixes (2026-07-23 sweep)**: (1) **`POST /api/pipeline-studio/validate` no longer 500s on a blank pipeline id** (`extensions/jaiclaw-pipeline` + `extensions/jaiclaw-pipeline-authoring`). Root cause: `PipelineDefinition`'s compact constructor threw `IllegalArgumentException` on blank id, which Jackson wrapped in `HttpMessageNotReadableException` → default framework 500 → SPA's Validate button lit up a generic network error instead of a `ValidationReport`. Fix A: the compact constructor now coalesces nulls to defaults without throwing (blank id is a legal *value*; boundary layers `PipelineRegistry.register`, `PipelineProperties` YAML loader, and `PipelineContext` continue to enforce "blank id is not registerable"). Fix B: `PipelineValidator.validatePipeline` gained a "check 0" that surfaces blank id as a normal `ValidationError(code=ID_BLANK, pipelineId="*", location="pipeline")` with early-return so downstream stage-ref checks don't cascade garbage rows. Fix C: `PipelineStudioController` gained a scoped `@ExceptionHandler(HttpMessageNotReadableException.class)` that translates any unreadable body into a `ValidationReport`-shaped response with a single `BODY_PARSE_ERROR` entry — defense-in-depth for malformed JSON and any future value-layer invariants. 3 new Spock cases in `PipelineValidatorSingleSpec` (blank-id no-throw at construction; blank-id produces one ID_BLANK error under `*`; no cascade with downstream stage-ref errors) + 2 in `PipelineStudioControllerSpec` (blank-id round-trips to ID_BLANK; malformed JSON round-trips to BODY_PARSE_ERROR). (2) **Studio Inspector no longer drops selection when a stage is renamed** (`apps/jaiclaw-pipeline-studio`). `useDraftStore.updateStage` now reconciles `selectedStageName` when `patch.name && patch.name !== name` — one extra `setSelectedStageName((prev) => (prev === name ? patch.name! : prev))` call. Non-rename patches (bean, agentId, uri) skip the branch and stay identical. 3 new Vitest cases in `test/draftStore.test.ts` (rename follows selection; non-rename patches don't touch selection; selection stays put when a *different* stage is renamed). **Also**: `frontend/tsconfig.json` gains `noEmit: true` and `package.json` build script switches from `tsc -b && vite build` to `tsc --noEmit && vite build`. Prior `tsc -b` output was emitting stale `.js` companions next to every `.ts`/`.tsx` source, which Vite would silently prefer during module resolution — this caused the P2 fix above to appear to not take effect until the stale artifacts were deleted. The `noEmit` change makes the type-check step explicit-purpose and prevents the drift permanently. Backend baseline 361 → 366; frontend baseline 20 → 23; both green. Original findings recorded in the TapCRM UAT sweep 2026-07-23.
- **`ApiKeyAuthenticationFilter` + `RateLimitFilter` skip-lists are now configurable** (`jaiclaw-security`). Prior releases hard-coded the filter skip-lists (`/api/health` + `/webhook/**` for the API-key filter; only `/api/**` was rate-limited). Downstream apps mixing an API-key surface (`/api/**`, `/mcp/**`) with a browser OIDC surface (`oauth2Login()`) on the same host could not cleanly opt browser-navigation paths out of the API-key check — the filter runs before Spring Security's `FilterChainProxy` and 401'd browser requests before the OIDC chain got a chance to redirect. Two new property paths close the gap: `jaiclaw.security.api-key-filter.skip-paths` (defaults to `[/api/health, /webhook/**]` — preserves prior runtime behavior) and `jaiclaw.security.rate-limit.skip-paths` (defaults to `[]`; layers *additional* exclusions on top of the existing `/api/**` whitelist gate). New nested `ApiKeyFilterProperties` record on `JaiClawSecurityProperties`; `RateLimitProperties` gains a `skipPaths` field with a backward-compat 4-arg constructor overload. `ApiKeyAuthenticationFilter` gains a fourth constructor overload `(ApiKeyProvider, TenantGuard, boolean, List<String>)` — the three existing constructors delegate to it with `null` (which the new constructor resolves to the hard-coded defaults), so downstream subclasses that call any of the pre-existing three constructor forms compile unchanged. `RateLimitFilter` gains a mirror `(int, int, int, List<String>)` overload with the same pattern. Both filters now match paths via Spring's `PathPattern` (built-in `**` / `*` semantics) — Spring Security 7.x removed the legacy `AntPathRequestMatcher`. 12 new Spock cases (3 in `ApiKeyAuthenticationFilterSpec`, 2 in `RateLimitFilterSpec`, 7 in `JaiClawSecurityPropertiesSpec`); all 88 module specs green. See the browser-OIDC recipe in `docs/user/pipeline/PIPELINE-DASHBOARD.md`.
- **`pipeline-author` blueprint + Claude Code skill** (extensions to `jaiclaw-blueprints` + new `.claude/skills/pipeline-author/`). `PipelineAuthorBlueprints` implements the `Blueprints` SPI and is auto-registered by `PipelineAuthorBlueprintsConfiguration` (added to the module's `AutoConfiguration.imports`); the resulting `BlueprintDefinition` has id `pipeline-author`, category `authoring`, and five slots (`pipeline_id` TEXT, `source_type` CHOICE default `per-file`, `trigger_type` CHOICE default `MANUAL`, `stage_type` CHOICE default `PROCESSOR`, `stage_ref` TEXT). Discoverable at boot via `curl /mcp/blueprints -d '{...blueprints_get id=pipeline-author...}'` when `jaiclaw.blueprints.enabled=true`. The blueprint's `promptTemplate` points authoring agents at the full step-by-step playbook at `.claude/skills/pipeline-author/SKILL.md`, which walks through 7 phases (pick source → pick trigger + stage → scaffold from `templates/inline.yml.tmpl` / `per-file.yml.tmpl` / `java-dsl.java.tmpl` → static validation via `pipeline_validate` MCP or `POST /api/pipeline-studio/validate` or boot-time `PipelineValidator.validateOrThrow()` → wire the trigger → verify via `/actuator/pipelines` → report). Static-validation only — the skill deliberately never invokes `pipeline_deploy` or `pipeline_trigger`; those are follow-up MCP calls the caller makes if desired. Adopter-modifiable YAML mirror shipped at `docs/blueprints/pipeline-author.yml` for teams wiring `jaiclaw.blueprints.yaml-location` at that directory. 7 Spock cases green in `PipelineAuthorBlueprintsSpec`.
- **Pipeline Studio SPA upgraded to React 19 + Vite 6** (`apps/jaiclaw-pipeline-studio`). `apps/jaiclaw-pipeline-studio/frontend/package.json` bumps `react`/`react-dom` `18.3.1 → 19.0.0`, `@types/react`/`@types/react-dom` `18.3.x → 19.0.0`, `vite` `5.4.11 → 6.0.7`. Every transitive dep (`@xyflow/react@12.4.4`, `@rjsf/core@5.24.0`, `@testing-library/react@16.1.0`, `@vitejs/plugin-react@4.3.4`) already peer-accepted React 19, so only the direct pins moved. Component-side changes: React 19's `@types/react` removed the global `JSX` namespace, so the ten `): JSX.Element` return-type annotations across the six Studio components were dropped in favour of TypeScript inference (`): JSX.Element | null` on `ValidationPanel` also dropped since the JSX literals type it). No runtime API drift — no `React.FC`, no `forwardRef`, no `useTransition` in Studio components, and `main.tsx` already uses the React-19-native `createRoot`. Java-side autoconfig (`PipelineStudioSpaAutoConfiguration`), `frontend-maven-plugin` Node pin (v20.11.1), and `vite.config.ts` unchanged. Unblocks downstream apps (TapCRM `clients.taptech.net/workflows/studio`) that embed the Studio components inside their own React-19 SPA — the previous React-18 pin forced `--legacy-peer-deps` or a component fork. 20 Vitest cases green, 3 Spock autoconfig specs green, Vite 6 production build clean.- Full channel-adapter migration to `RestClient` with per-channel HTTP-abstraction interfaces (spec-mockable via Spock).
- Embabel `2.0.0-SNAPSHOT` (Boot-4 line) resolves from `repo.embabel.com/libs-snapshot`; `jaiclaw-embabel-delegate` recompiles clean, 19 tests green.
- JKube 1.19 image builds green for `jaiclaw-gateway-app` + `jaiclaw-shell`.
- Docker/agentmind/kanban/CLI/pipeline e2e suites green on the Boot-4 stack (pipeline-e2e `broken` YAML fixture triggers Boot 4's stricter property binding *before* `PipelineValidator` fires — framework validator still catches misconfiguration; fixture needs a rework to keep validator as the failure surface).
- **Pipeline render surface (`jaiclaw-pipeline`, Increment A)** — on-demand ASCII + HTML visualization of a pipeline run. `PipelineRenderService` composes definition + execution summary into three views: `compact` (one-liner-per-stage, default, chat-friendly), `table` (multi-column Unicode box-drawing status board), `flow` (top-to-bottom stage boxes with arrows). ASCII output respects `RenderProfile` widths (shell_80/120, slack_desktop/mobile, telegram/discord/email); HTML snippets use inline `style=""` on every element with stable `jaiclaw-pipeline-*` class names + `data-*` attributes so any SPA can `innerHTML = snippet` and target elements by class or data attribute. Flow view supports two HTML formats — `div` default nested boxes, `svg` for dashboards. REST endpoints `GET /api/pipelines/{id}/render` (text/plain) and `GET /api/pipelines/{id}/render.html` (text/html snippet). Fourth agent tool `pipeline_render` + fifth MCP tool of the same name so LLMs can post a ready-to-paste ASCII block into Slack/Telegram/shell without an HTTP round-trip. New shell command `pipeline render --view compact|table|flow [--html]` with local-bean-vs-remote-HTTP auto-detection. 45 new Spock specs green (`PipelineViewModelSpec`, `PipelineAsciiRendererSpec`, `PipelineHtmlRendererSpec` with jsoup-verified class-name contract, `PipelineRenderServiceSpec`, `PipelineRenderToolSpec`, plus MCP + shell command extensions).
- **Live pipeline visualization surface (`jaiclaw-pipeline`)** — six first-class typed `HookEvent` subclasses (`PipelineExecutionStartedEvent`, `PipelineExecutionCompletedEvent`, `PipelineExecutionFailedEvent`, `PipelineStageStartedEvent`, `PipelineStageCompletedEvent`, `PipelineStageFailedEvent`) fired alongside the legacy `AgentStarted/ToolCall*/AgentEnded` mapped events (both permanent). New SSE endpoints `/api/pipelines/{id}/events` and `/api/pipelines/events` (whole-system) with per-tenant caps, heartbeat, and initial snapshot payload. Plus three native `ToolCallback`s (`pipeline_list/trigger/status`) for the agent runtime, a four-tool MCP provider at `/mcp/pipeline` for external MCP clients (Claude Desktop, etc.), and five shell commands (`pipeline list/trigger/status/recent/watch`) in `jaiclaw-shell-commands` with local-bean-vs-remote-HTTP auto-detection. 36 new Spock specs green.
- **New module: `jaiclaw-github-copilot`** — Spring AI `ChatModel` adapter over the official `com.github:copilot-sdk-java`. Exposes GitHub Copilot's multi-model backend (GPT, Claude, Gemini variants) through the same `ChatModel` interface every other JaiClaw provider uses. Bidirectional tool-definition bridge, per-call session strategy, in-process tool execution. Opt-in via `jaiclaw.copilot.enabled=true`; delegates auth to the local `gh copilot` CLI (single-user provider — `jaiclaw.tenant.mode=multi` triggers a WARN). Companion `jaiclaw-starter-github-copilot` meta-pom. 18 Spock specs green. See `docs/user/COPILOT-INTEGRATION.md`.
- **New modules: `jaiclaw-web-errors-{core,mvc,webflux}`** — framework default web exception handlers that fix the "catch-all `Throwable` → 500 with `ex.getMessage()`" pattern present in every consuming app. The MVC variant registers a `@RestControllerAdvice` at `Ordered.LOWEST_PRECEDENCE - 1` (adopter advice always wins); the WebFlux variant registers an `ErrorWebExceptionHandler` at `Ordered.HIGHEST_PRECEDENCE + 100` (higher precedence than Spring Boot's `DefaultErrorWebExceptionHandler`, so reactive `NoResourceFoundException` finally reaches JaiClaw before Boot's default 500 handler swallows it). Both share a stack-agnostic `WebErrorMapper` in `-core` that categorises framework exceptions (404 / 405 / 415 / 406 / validation / 401 / 403 / `ResponseStatusException`) via class-name string matching — no Spring web-stack dependency on the shared module. Bodies default to opaque (`"Not Found"` / `"Internal Server Error"`) so scanners can't fingerprint the app; flip `jaiclaw.web.errors.body-format=problem-detail` for RFC 7807 JSON. Every 5xx routes through a `WebErrorLogger` SPI that logs at ERROR with the full throwable as the last argument (matches the taptech-company logging policy line 114-116). Auto-enabled via `jaiclaw-spring-boot-starter`; opt out with `jaiclaw.web.errors.enabled=false`. 38 Spock specs green (20 mapper + 9 MVC + 9 WebFlux). See `docs/user/WEB-ERROR-HANDLING.md`.
- **New module: `jaiclaw-pipeline-processors`** — Phase 4 of the Pipeline Studio buildout. Baseline processor pack that makes the Studio palette useful on day one: **~15 core processors** (Transform: `Template`, `Regex Extract`, `Regex Replace`, `Trim / Case / Truncate`, `JSON Path Extract`, `JSON Validate`, `JSON ↔ CSV`, `XML → JSON`, `HTML → Text`, `Markdown → HTML`, `Chunk / Split`; Control: `Filter Gate`, `Set Metadata`; Data: `HTTP Fetch`, `File Read`, `File Write`; Integration: `Tool Invoke` (runs any `ToolRegistry` tool as a stage), `Memory Search` (opt-in via `jaiclaw-memory`), `Document Parse` (opt-in via `jaiclaw-documents`)). **7 AI presets** (Tier 2, YAML resources under `META-INF/jaiclaw-pipeline-presets/`): Summarize, Classify, Extract-to-JSON, Translate, Sentiment, Redact PII, Draft Reply — each carries a prompt template with `{{config.field}}` placeholders the Studio inspector fills. **6 Camel-URI templates** (Tier 3, YAML resources under `META-INF/jaiclaw-pipeline-camel-templates/`): Send Email (SMTP), Kafka Publish, HTTP POST, JDBC Query, S3 File Archive, Log — parameterised URIs the Studio substitutes into `CAMEL` stages, subject to the Phase 3 URI-scheme allowlist. **Engine addition**: `PipelineRouteBuilder.STAGE_METADATA_PREFIX` exchange-property escape hatch — the runtime copies any property prefixed `jaiclaw.stage-meta.` into the completing stage's `StageOutput.metadata`, enabling downstream `{{stages.X.metadata.k}}` reads without touching the immutable `PipelineContext` shape. `PipelineCatalogService` in `jaiclaw-pipeline-authoring` gains reflection-based discovery of `PipelinePresetLoader` + `CamelTemplateLoader` beans so the catalog endpoint surfaces both new arrays automatically when the processors module is on the classpath. `PipelinePresetLoader` + `CamelTemplateLoader` use `classpath*:META-INF/...` patterns so downstream apps drop in their own YAMLs to extend the palette — no code required. Every core processor is `@ConditionalOnMissingBean`-gated; integration processors are additionally `@ConditionalOnBean(DocumentParser | MemorySearchManager | ToolRegistry)`-gated so they only register when their runtime SPI is present. Opt-in via `jaiclaw.pipeline.processors.enabled=true` (default true). Not pulled by `jaiclaw-spring-boot-starter` — adopters add the dep explicitly. 39 Spock specs green (16 Transform + 8 Control + 4 File + 5 Tool + 6 Preset/Camel loader). See `docs/user/pipeline/PIPELINE-PROCESSOR-CATALOG.md`.
- **Pipeline Studio Phase 3 — hot deploy + test-run + role-based authz + URI-scheme allowlist + MCP authoring tools** (extensions to `jaiclaw-pipeline` + `jaiclaw-pipeline-authoring` + `jaiclaw-pipeline-studio`). New design doc `docs/dev/pipeline/PIPELINE_HOT_RELOAD.md` covers the runtime semantics (route add / remove / replace via `CamelContext.addRoutes` + `RouteController.stopRoute` with a bounded drain timeout, per-pipelineId `ReentrantLock` for serialised access, single-JVM scope, multi-replica coordination deferred as a future SPI). Engine changes: `PipelineSecurityProperties.allowedUriSchemes` (nullable field, backward-compat overload; default `direct, seda, log, vm, timer, quartz`), two new sealed `HookEvent` subclasses `PipelineDeployedEvent` + `PipelineUndeployedEvent` (both `@Experimental`). New authoring surface: `PipelineLifecycleManager` (deploy / undeploy / redeploy with validation + rollback + audit + hook + Spring `ApplicationEventPublisher` fan-out), `PipelineTestRunService` (deploys to a sandboxed `__draft__{id}__{uuid}` id, MANUAL trigger + LOG output, `PipelineGateway.triggerAndAwait`, auto-undeploy), `PipelineDeploymentController` at `/api/pipeline-studio/drafts/{id}/{deploy,undeploy,redeploy,test-run}` (validation + URI-scheme allowlist run before every state change), `UriSchemeAllowlist` (walks CAMEL stage URIs + CAMEL_URI triggers + CAMEL_URI outputs + per-stage transport URIs; enforced only on `STUDIO` origin), `PipelineAuthzExpressions` bean referenced from `@PreAuthorize` SpEL on every endpoint (four configurable role names: viewer / author / deployer / runner; blank role short-circuits to "any authenticated principal"; adopters without Spring Security get inert annotations), `PipelineAuthoringMcpToolProvider` mounts two MCP tools at `/mcp/pipeline-authoring` (`pipeline_validate` always on; `pipeline_deploy` gated on `jaiclaw.pipeline.authoring.mcp.deploy-enabled=true`, default false). Studio SPA gets a `DeployToolbar` component below the canvas (Deploy / Undeploy / Redeploy buttons + inline Test-run panel showing status, duration, per-stage outputs). 20 new Spock specs green (8 lifecycle manager + 7 URI allowlist + 5 authz expressions); combined pipeline (316) + authoring (40) modules stay green. See `docs/user/pipeline/PIPELINE-STUDIO-API.md` § Phase 3 and `docs/dev/pipeline/PIPELINE_HOT_RELOAD.md`.
- **New module: `jaiclaw-pipeline-studio`** — Phase 2 of the Pipeline Studio buildout. React Flow SPA packaged as a jar of static resources under `META-INF/resources/studio/` + a `PipelineStudioSpaAutoConfiguration` that maps unmatched `/studio/**` requests to `index.html` so React Router owns client-side navigation. Three-pane layout: **Palette** (grouped by category from the Phase 1 catalog, search filter, click-to-append), **Canvas** (linear vertical React Flow — trigger pinned top, output pinned bottom, click to select stage), **Inspector** (schema-driven `@rjsf` forms — per-stage-type panels for AGENT / PROCESSOR / CAMEL, pipeline-level pane when no stage selected, config sub-form driven by the processor's `configSchema()` from the catalog). Top toolbar: Validate (POST /validate → ValidationPanel below the canvas with click-to-focus-stage), YAML toggle (two-way editor via `js-yaml` — Apply parses + replaces draft, Download YAML matches the per-file format loaded by `PipelineFileLoader`), Save (POST/PUT with `If-Match` optimistic-lock revision). Client-side draft store (`useDraftStore` hook — insert / update / move / remove stages, dirty tracking) so mutations don't round-trip on typing. **Build stack**: React 19 + TypeScript + React Flow (xyflow) + `@rjsf/core` + `js-yaml` + Vite 6 + Vitest, wired via `frontend-maven-plugin` (Node pinned at v20.11.1 in the plugin, no global install needed) under a `-Pfrontend` profile — default build is Java-only so a developer without Node can still `./mvnw install` the reactor. Studio autoconfig is enabled by default (`@ConditionalOnClass(DispatcherServlet)` + `matchIfMissing=true` on `jaiclaw.pipeline.studio.spa.enabled`); adopters serve the SPA at `/studio` by adding the dep. 43 tests green (40 Vitest — draft store 8, palette 4, YAML view 4, validation panel 4; 3 Spock — SPA autoconfig). See `docs/user/pipeline/PIPELINE-STUDIO.md`.
- **New module: `jaiclaw-pipeline-authoring`** — Phase 1 of the Pipeline Studio buildout. Backend-only authoring plane exposing `/api/pipeline-studio/*` REST endpoints: draft CRUD with optimistic locking via `If-Match: "{revision}"` header (409 on mismatch), per-draft validate + anonymous-payload validate, catalog for palette metadata (trigger/stage/output/error-strategy enums + `@PipelineProcessor`-annotated beans + bare `Function<String,String>` bean names + `ChannelRegistry` ids), hand-maintained JSON Schema for `PipelineDefinition` at `GET /schema`, YAML round-trip (export + import via `PipelineYamlParser`), template-variable listing at `GET /drafts/{id}/variables?stage=X` (computed by simulating `PipelineContext.availableVariables()` up to the target stage). `PipelineDraft` record: id + revision + definition + tenantId + status (DRAFT|VALIDATED|DEPLOYED|DISABLED) + origin (STUDIO|YAML_IMPORT|CODE_BEAN) + lastModifiedAt. `PipelineDraftStore` SPI with `JsonFilePipelineDraftStore` reference impl — tenant-scoped `{basePath}/{tenantId}/{id}.json` layout, `.tmp`-and-atomic-move writes. **Engine-side additions to `jaiclaw-pipeline`**: (1) new `@PipelineProcessor` annotation + `ConfigurableStageProcessor` SPI (`process(exchange, stage, context, config)` + `configSchema()`) for palette-first-class processors — bare `Function<String,String>` beans continue to work unchanged as "custom bean" nodes; (2) `PipelineRegistry.replace(...)` + `unregister(...)` (register delegates to replace); (3) new `PipelineValidator.validate(PipelineDefinition)` per-definition overload for the Studio's validate-a-draft endpoint; (4) `StageDefinition.config` nullable `Map<String,String>` field threaded through `BeanStageProcessor` to `ConfigurableStageProcessor` implementations. All engine changes are backward-compatible via the standard overload-constructor pattern. Opt-in via `jaiclaw.pipeline.authoring.enabled=true` (explicit, not matchIfMissing — endpoints unauthenticated until Phase 3). 35 new Spock specs green (6 registry + 4 dispatch + 5 validator overload + 8 draft store + 3 catalog + 9 controller MockMvc). See `docs/user/pipeline/PIPELINE-STUDIO-API.md` and `docs/dev/pipeline/PIPELINE-STUDIO-PROCESSORS-SPI.md`.
- **New module: `jaiclaw-pipeline-dashboard`** — Phase 0 of the Pipeline Studio buildout (per `docs/dev/pipeline/PIPELINE-STUDIO-ANALYSIS.md`). Read-only web dashboard served by any gateway that has `jaiclaw-pipeline` on the classpath. Vanilla HTML/CSS/JS as classpath resources — no React, no Vite, no build toolchain. `PipelineDashboardController` serves the HTML shell at `/pipelines/dashboard` + a `whoami` endpoint reading `TenantContextHolder` for the multi-tenant indicator. `PipelineDashboardAutoConfiguration` gated on `@ConditionalOnClass(DispatcherServlet)` + `@ConditionalOnProperty(jaiclaw.pipeline.dashboard.enabled, matchIfMissing=true)`; opt out with `jaiclaw.pipeline.dashboard.enabled=false`. UI consumes the existing surfaces: `/actuator/pipelines` for the list, `/api/pipelines/{id}/render.html?view=flow&format=svg` for the diagram, `/actuator/pipelines/{id}` for execution history, `/api/pipelines/{id}/events` (SSE) for the live event stream. Live overlay: matches `data-stage="X"` attributes on the server-rendered SVG so stage boxes light up as `active` / `completed` / `failed` in real time. Trigger form POSTs to `/api/pipelines/trigger` using the operator-managed alias map. Not pulled by `jaiclaw-spring-boot-starter` — adopters add the dependency explicitly. 6 Spock specs green (3 autoconfig + 3 controller MockMvc). See `docs/user/pipeline/PIPELINE-DASHBOARD.md`.
- **New module: `jaiclaw-session-redis`** — Redis-backed `SessionManager` for durable chat history that survives pod restarts. Closes the durable-backend follow-up piece (the SPI + `InMemorySessionManager` default shipped in 0.9.1; this ships the Redis backend). Two Redis keys per session (`{prefix}:{tenantId}:{sessionKey}` metadata blob + `:msgs` LIST of message envelopes) plus a per-tenant index SET. `RPUSH` on the hot `appendMessage` path; `WATCH/MULTI/EXEC` for atomic `transitionState` compare-and-set with 3-retry budget. Tenant scoping via `TenantGuard.resolveTenantPrefix()`; belt-and-braces re-validation on read against the decoded `Session.tenantId` matches `InMemorySessionManager`. Hand-rolled `SessionCodec` with an explicit `"type"` discriminator on each Message envelope — the sealed `io.jaiclaw.core.model.Message` hierarchy round-trips without touching core. Forward-compat on decode: unknown fields ignored, missing optionals default. Configurable TTL (default 30d). Opt-in via `jaiclaw.agent.session.backend=redis` + `jaiclaw.agent.session.redis.{prefix,ttl}`; falls back to the framework's `InMemorySessionManager` otherwise. Not pulled by `jaiclaw-spring-boot-starter` — adopters add the dependency explicitly. 32 new Spock specs green (12 codec + 15 manager against mocked `StringRedisTemplate` + 5 autoconfig). See `docs/user/SESSION-BACKENDS.md`.
- **Pipeline author-declared result slot (`jaiclaw-pipeline`)** — pipelines can now declare a caller-visible completion string that flows through the summary + status endpoint + SSE. New `PipelineResult` interface (`RESULT_KEY = "__result__"`) + `TextResult` convenience record. Authors declare a result three ways (resolution priority): (1) a stage bean writes `exchange.setProperty(PipelineResult.RESULT_KEY, "...")` — the runtime copies it into that stage's `StageOutput.metadata` and the completion path walks `stageOutputs` in reverse insertion order to find the first non-blank one; (2) a definition-level `PipelineBuilder.resultTemplate("...")` resolved via `TemplateResolver` (persists to YAML through the new nullable `PipelineDefinition.resultTemplate` field); (3) fallback `"SUCCESS"` so callers never see `null` on the happy path. Nullable `result` field added to `PipelineExecutionSummary`, `StatusBody`, and `PipelineExecutionCompletedEvent` — all 4 KB-capped with the same `"…[truncated]"` marker as `failureReason`. Failed executions keep `result = null`. Backward-compat overloads keep the 5-arg `.of(...)` factory, the 2-arg `completedSuccessfully(...)`, the 2-arg `succeeded(...)`, and the 1-arg `firePipelineEnd(ctx)` working unchanged. 16 new Spock specs green (`PipelineResultResolutionSpec` × 8 + `PipelineExecutionSummaryResultSpec` × 6 + `PipelineHookFirerResultSpec` × 2).

### Known limitations (superseded by 1.1.0)

- `1.0.0` was **Nexus-only** — it carried `embabel-agent:2.0.0-SNAPSHOT` transitively, which Central rejects. **Resolved in 1.1.0**: Embabel `1.5.0` GA landed on Maven Central on 2026-08-11, and JaiClaw `1.1.0` (2026-08-13) is the first Central publish of this line. Adopters starting fresh should skip 1.0.0 and go straight to 1.1.0.

---

## 0.4.0

Released 2026-05-18.

### New Features

- **Pluggable Telegram HTTP Client** — `TelegramAdapter` now accepts an injectable `TelegramHttpClient` interface instead of using a hardcoded `RestTemplate`. The default implementation (`DefaultTelegramHttpClient`) uses JDK `HttpClient` with proxy support via `ProxyAwareHttpClientFactory`. Custom implementations can be provided as Spring beans.

- **Pluggable Telegram Polling Strategy** — A new `TelegramPollingStrategy` interface allows replacing the built-in `getUpdates` polling loop. The framework ships a `CamelTelegramPollingStrategy` that uses Apache Camel's Telegram component for polling, which is auto-configured by `CamelPollingAutoConfiguration` when Camel is on the classpath.

- **Gateway Message Filter Framework** — New `GatewayMessageFilter` interface in `jaiclaw-gateway` allows inserting message filters between channel adapters and `GatewayService`. When a filter bean is present, `FilteredGatewayLifecycle` is used instead of the default `GatewayLifecycle`. `TelegramUserIdFilter` now implements this interface for defense-in-depth user authorization and rate limiting.

- **Tools Configuration Environment Fallback** — Added `resolveToolsFromEnvironment()` in `JaiClawAutoConfiguration` to work around Spring Boot's silent failure when binding deeply nested records inside `Map<String, Record>`. The `jaiclaw.agent.agents.{name}.tools.profile` property is now read directly from the `Environment` as a fallback, following the same pattern used for `llmOverride` and `loopDelegateOverride`.

- **Telegram Markdown Fallback** — `TelegramAdapter.sendText()` now catches Telegram API "can't parse entities" errors and retries the message without `parse_mode`, ensuring delivery even when LLM responses contain malformed Markdown.

- **Empty Attachment Guards** — `TelegramAdapter.extractAttachments()` now checks `!fileId.isBlank()` before attempting downloads for document, photo, video, audio, and voice attachments. This prevents spurious 400 errors from Camel's `IncomingMessage` serialization which includes empty attachment objects.

### Changes

- **AgentRuntime Thread Pool** — `AgentRuntime` now uses a bounded virtual thread executor instead of an unbounded cached thread pool, preventing thread starvation under load.

- **TenantAgentRuntimeFactory Logging** — Added INFO-level logging for tool resolution, showing profile, registry size, resolved tool count, and tool names per tenant. Useful for diagnosing tool visibility issues.

- **SkillLoader JAR FileSystem Fix** — Fixed `SkillLoader` to handle JAR-based `FileSystem` instances correctly when scanning bundled skills from classpath resources.

### Configuration

New Telegram configuration properties:

| Property | Default | Description |
|---|---|---|
| `jaiclaw.channels.telegram.http-client` | `default` | HTTP client implementation: `default` (JDK HttpClient) or bean name |
| `jaiclaw.channels.telegram.polling-strategy` | `builtin` | Polling strategy: `builtin` (getUpdates loop) or `camel` (Apache Camel) |
| `jaiclaw.channels.telegram.rate-limit` | `10` | Max messages per minute per user (auto-configured `UserRateLimiter`) |
| `jaiclaw.channels.telegram.allowed-users` | — | Comma-separated Telegram user IDs for authorization |

### New Classes

| Class | Module | Description |
|---|---|---|
| `TelegramHttpClient` | jaiclaw-channel-telegram | Interface for pluggable HTTP transport |
| `DefaultTelegramHttpClient` | jaiclaw-channel-telegram | Default JDK HttpClient implementation |
| `TelegramPollingStrategy` | jaiclaw-channel-telegram | Interface for pluggable polling |
| `CamelTelegramPollingStrategy` | jaiclaw-channel-telegram | Apache Camel-based polling implementation |
| `CamelPollingAutoConfiguration` | jaiclaw-spring-boot-starter | Auto-configures Camel polling when Camel is on classpath |

---

## 0.3.0

Released 2026-05-10.

### New Features

- **Project Scaffolder** — New `jaiclaw-project-scaffolder` CLI tool for YAML manifest-driven project generation. Generates complete Spring Boot project structures from declarative specifications.

### Infrastructure

- Version bump to 0.3.0 release. All modules aligned to 0.3.0.

---

## 0.2.0

Released 2026-05-04.

### New Features

- **OAuth Resource Owner Password Flow** — Added `ResourceOwnerPasswordFlow` in `jaiclaw-identity` supporting Keycloak (`KeycloakOAuthProvider`) and Spring Authorization Server (`SpringAuthServerOAuthProvider`). `OAuthFlowManager` updated to handle the new flow type.

- **MiniMax Thinking Filter** — New `MiniMaxThinkingFilterAutoConfiguration` in `jaiclaw-spring-boot-starter` wraps all `ChatModel` beans via `BeanPostProcessor` to strip MiniMax's always-on thinking content blocks from responses. Enabled by default (`jaiclaw.models.minimax.filter-thinking: true`). Disable with `jaiclaw.models.minimax.filter-thinking: false`.

### Dependency Upgrades

- Embabel Agent: 0.3.4 → 0.3.5
- Spring Shell: 3.4.0 → 3.4.2
- Maven GPG Plugin: 3.2.7 → 3.2.8

### Infrastructure

- Added Spock test support to `jaiclaw-spring-boot-starter` (groovy, spock-core, byte-buddy, gmavenplus-plugin)
- New test specs for OAuth ROPC flow (3 specs) and MiniMax Thinking Filter (1 spec)
- Documentation updates to `OPERATIONS.md` covering MiniMax Thinking Filter configuration

## 0.1.0

Released 2026-04-22. Initial release.

### Baseline

- **10 core modules** — jaiclaw-core, jaiclaw-channel-api, jaiclaw-config, jaiclaw-tools, jaiclaw-agent, jaiclaw-skills, jaiclaw-plugin-sdk, jaiclaw-memory, jaiclaw-security, jaiclaw-gateway
- **7 channel adapters** — Telegram, Slack, Discord, Email, SMS, Signal, Teams
- **25 extension modules** — documents, media, audit, compaction, browser, code, cron, voice, identity, canvas, docstore, subscription, tools-k8s, tools-security, calendar, messaging, discord-tools, slack-tools, voice-call, camel, embabel-delegate, docs, and more
- **4 standalone CLI tools** — perplexity, rest-cli-architect, skill-creator, prompt-analyzer
- **3 runnable apps** — gateway-app, shell, cron-manager-app
- **19 starters** — auto-configuration modules for all major features
- **25 examples** — demonstrating channels, tools, skills, MCP, Embabel integration, and more
- **BOM** (`jaiclaw-bom`) for version alignment
- **Maven plugin** (`jaiclaw-maven-plugin`) with `jaiclaw:analyze` goal for CI token budget enforcement
- **Multi-tenancy** — single/multi mode with JWT-based tenant resolution
- **MCP hosting** — tool and resource providers via REST, SSE, and stdio
- **Security hardening** — opt-in profile with SSRF protection, webhook verification, timing-safe comparisons
- **500+ Spock tests** across 28+ modules
