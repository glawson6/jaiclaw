# Changelog

All notable changes to JaiClaw are documented in this file. The format
loosely follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/);
versions follow [Semantic Versioning](https://semver.org/spec/v2.0.0.html).
1.0.0 stamps semver stability on the framework shape; the pre-1.0 caveat
below applies only to the 0.9.x line and earlier.

For deep release notes (per-module changes, breaking-change migration
hints, full lists of new examples), see `releases/release-X.Y.Z.md`.

## [Unreleased]

Owed after 2.0.0: Part E Logto adapter; per-tool OAuth scopes; the A2A / checkpoint
scope in `docs/issues/IMPLEMENTATION-PLAN-1.3.0.md`.

### Changed — build

- **Published POMs name their release tag.** `<scm>` now carries `<tag>` and a
  `tree/<tag>` URL; `scripts/set-scm-tag.sh` sets them to `vX.Y.Z` on the release commit
  and back to `HEAD` / `main` afterwards. Child modules no longer append their artifactId
  to the inherited SCM URLs, which produced links that did not exist.
- **Only the required checksums go to Maven Central** (`.md5`, `.sha1`): 4 files per
  artifact instead of 6.

## [2.0.0] - 2026-12-30

A major version: secure-by-default behaviour changes plus removed public constructors.
Release notes: [`releases/release-2.0.0.md`](releases/release-2.0.0.md). New guides:
[Reminders](docs/user/REMINDERS.md), [Calendar API](docs/user/CALENDAR-API.md),
[macOS notification channel](docs/user/MACOS-NOTIFICATION-CHANNEL.md).

### Changed (breaking) — the 2026-11-16 HIGH findings

Upgrade guide: [`docs/MIGRATION-2.0.md`](docs/MIGRATION-2.0.md).

- **Tool profile `MINIMAL` by default, and enforced (SEV-003).** The caller's tool
  profile now limits the tools offered to the model (it was carried but never
  applied, so the default, the JWT/OIDC role mapping and the webhook clamp had no
  effect). `default-tool-profile: FULL` restores the old behaviour with a WARN.
- **Calendar and reminder tools are tagged with tool profiles.** They were built
  `FULL`-only, so at the new `MINIMAL` default none was visible. `CalendarToolProfiles`
  tags them by base name: read tools (`list_events`, `list_reminders`, `time_lookup`, …)
  for `MINIMAL`, `WEBHOOK_SAFE`, `MESSAGING` and `CODING`; write tools (`create_event`,
  `complete_task`, `snooze_reminder`, …) for `MESSAGING` and `CODING` only; unknown names
  stay `FULL`-only. Applied in `AbstractCalendarTool`, so every calendar tool subclass is
  covered.
- **`shell_exec` runs an argv list, not `sh -c` (SEV-003).** Shell syntax is refused
  unless `jaiclaw.tools.exec.allow-shell-syntax: true`.
- **kubectl read-only by default (SEV-004);** no shell syntax in any policy.
- **The starter brings `jaiclaw-security` (SEV-007):** api-key by default for servlet
  apps; `mode: none` warns, needs a loopback bind, and fails startup when
  `jaiclaw.security.production=true`.
- **Blank roles never admit anonymous callers (SEV-005);** under `mode: none` the admin,
  GDPR and Pipeline Studio routes now return 403.
- **Webhook signature verification on by default (SEV-006, SEV-064).** Telegram
  (`verify-webhook`), Slack and LINE (`verify-signature`) and Discord Interactions
  (`verify-signature`) now verify by default. An enabled channel that receives webhooks fails
  startup when its secret is missing, naming the property; polling Telegram, Socket-Mode Slack
  and a Gateway-WebSocket Discord bot need none. LINE and Discord refuse requests with a
  missing signature header. Turning verification off logs a WARN. The gateway app now honours
  `DISCORD_USE_GATEWAY` (it was hard-coded to false).
- **Calendar tools no longer take `tenantId` from the model (SEV-002).**
- **Pipeline triggers run as the caller's tenant (SEV-001/002):** a foreign tenant
  needs `jaiclaw.pipeline.http-trigger.tenant-override-role`; pipeline tools no longer
  take `tenantId`.
- **A tool profile per API key (SEV-065).** `jaiclaw.security.api-keys[].tool-profile`
  sets a key's profile; otherwise the key's `role` goes through
  `jaiclaw.security.role-mapping.role-to-profile` (the mapping JWT uses), then
  `default-tool-profile`. One FULL admin key no longer forces a FULL default. The
  `/actuator/jaiclaw-api-keys` endpoint shows each key's effective profile and its source.
- **`jaiclaw.security.jwt.*` and `jaiclaw.security.role-mapping.*` now bind (fix).** Their
  nested records had a second public constructor — the Boot 4 record-binder trap — so on
  the Spring Boot 4 line they silently bound to defaults: `jwt.secret` was always null, so
  `mode: jwt` could not start, and role mappings were ignored. Existing role mappings now
  take effect.
- **Pipeline executions are tenant-scoped (SEV-063).** In multi-tenant mode the status
  endpoint, render endpoints, `pipeline_status` / `pipeline_render` (agent and MCP) and
  the SSE snapshot and live events show only the caller's tenant's executions; another
  tenant's execution looks exactly like a missing one. Live SSE events had reached every
  tenant's subscribers. Render's "most recent execution" now picks the newest run (it
  picked the oldest).
- **Messaging MCP server authenticated, role-gated and tenant-scoped (SEV-008),**
  with explicit channel allow-lists (empty now means none) and all-or-nothing
  broadcasts (SEV-005b).
- **Cron jobs cannot run above their creator's tool profile (SEV-067).** `create_job` took
  `toolProfile` from the caller unchecked, so a chat user at MINIMAL could schedule a FULL job
  (shell, kubectl) that ran unattended later. A job's profile is now the least privileged of
  the requested profile, the caller's own profile (when the request is authenticated) and the
  new ceiling `jaiclaw.cron.manager.max-tool-profile` (default `MESSAGING`). Requests above it
  are lowered, not rejected; the `create_job` result says so, and the stored job holds the
  lowered profile. Jobs already stored above the ceiling run at the ceiling, with a WARN once
  per job. An unknown `toolProfile` is now a tool error listing the valid values. Set the
  ceiling to `CODING` or `FULL` explicitly to keep such jobs.

### Changed — what gets published

- **Nexus and Central publish the same 131 modules.** The examples and the runnable
  apps (`jaiclaw-gateway-app`, `jaiclaw-shell`, `jaiclaw-cron-manager-app`) are no longer
  published to Maven Central; they were going there because
  `central-publishing-maven-plugin` ignores `maven.deploy.skip`. The release commands
  pass `-Dcentral.publish=true` to keep them out of the reactor. The BOM drops
  `jaiclaw-gateway-app` and `jaiclaw-shell`.
- **Seven libraries reach Nexus for the first time:** `jaiclaw-prompt-analyzer` and
  `jaiclaw-project-scaffolder` (compile dependencies of `jaiclaw-maven-plugin`, which
  could not be resolved from Nexus), `jaiclaw-rest-cli-architect`, `jaiclaw-skill-creator`,
  `jaiclaw-perplexity`, `jaiclaw-shell-commands` and `jaiclaw-pipeline-studio`.

### Added

- **Tool profile for verified, allow-listed webhook senders (opt-in).**
  `jaiclaw.gateway.webhook.verified-sender-tool-profiles.<channelId>: MESSAGING` lifts the
  `WEBHOOK_SAFE` clamp for a `/webhook/{channelId}` message that passed the channel's
  signature verification and came from a sender on its non-empty allow-list, so an
  allow-listed Telegram user can reply `done <id>` / `snooze <id> 1h`. Applied in
  `GatewayService.onMessage`, after the adapter accepted the message; the Telegram check
  re-verifies the secret-token header and `sender_id` itself. `CODING`/`FULL` need
  `allow-privileged-verified-sender-profiles: true`; an unregistered channel, verification
  off or an empty allow-list fails startup. New SPI `WebhookSenderVerifier`. Unset keeps
  today's behaviour.

### Security

- **OSV dependency gate in CI.** `security-deps.yml` gains a keyless `osv-check` job:
  `scripts/osv-check.py` queries OSV.dev for every third-party coordinate the reactor
  resolves (650 today) and fails on any advisory not accepted in
  `.security/osv-ignore.json`. An accepted entry needs a reason and a review date, and
  stops counting once it expires or OSV lists a fixed version — so the JJWT entry
  (CVE-2026-142242, no fix yet) turns the gate red as soon as a JJWT fix ships. The NVD
  job now fails up front, with instructions, when `NVD_API_KEY` is not set, instead of
  producing an empty scan.
- **OpenTelemetry 1.62.0 → 1.69.1** (CVE-2026-118259, quadratic CPU in W3C `tracestate`
  parsing). The API arrives through the Anthropic Java SDK; the OpenTelemetry BOM is
  imported ahead of Spring Boot's until Boot manages ≥ 1.67.0.
- **`plexus-utils` 3.5.1 → 3.6.1** in `jaiclaw-maven-plugin` (CVE-2025-67030, provided
  scope, never shipped); the dependency-check suppression for it is removed.
- **jsoup classpath guard.** `JsoupClasspathGuardSpec` fails the build if a second copy of
  jsoup becomes active: every `org.jsoup` class must resolve from the jsoup artifact alone,
  and jinjava's unrelocated jsoup overlay must stay inert (no `Multi-Release: true`).
- **Spring AI 2.0.1 → 2.0.4 and Embabel 1.5.4 → 1.5.6**, together. Spring AI 2.0.3
  fixed 13 CVEs (two LOW ones reachable here: CVE-2026-59337, full prompt logged at
  WARN, and CVE-2026-59336, Bedrock media-URL SSRF blocklist); 2.0.4 adds two
  vector-store fixes JaiClaw does not ship. The upgrade had been held since 2026-10-26
  because Spring AI 2.0.2's Anthropic SDK broke Embabel's Anthropic client behind
  MiniMax's Anthropic-compatible endpoint (401 "invalid x-api-key"). Embabel 1.5.6 is
  built on Spring AI 2.0.3, so both paths now resolve Anthropic Java SDK 2.75; e2e
  scenarios 3 and 6a–6g pass against MiniMax, including the LLM-backed Embabel
  pipeline (6g). Upgrade Spring AI and Embabel together.

- **Spring Boot 4.1.3 → 4.1.4** for the Spring advisories of 2026-12-17: Spring
  Framework 7.0.12 (CVE-2026-123897 data-binder DoS, CVE-2026-123889, -123896,
  -59451), Spring Security 7.1.4 (CVE-2026-59402, -59421, -59423, -59448, -59458,
  -59459) and Micrometer 1.17.4, plus Netty 4.2.22, Tomcat 11.0.30 and Jackson 3.1.9.
- **Spring Cloud 2025.1.4 → 2025.1.6**: Spring Cloud Commons 5.0.6
  (CVE-2026-123883) and Config 5.0.8 (CVE-2026-59447, -59453).
- **Spring Shell 4.0.3 → 4.0.4**, which brings jline 3.30.17 and closes the
  jline ReDoS (CVE-2026-77420) on the Spring Shell path.
- **JWT tokens are screened before JJWT parses them.** JJWT through 0.13.0 inflates
  compressed tokens without a limit (CVE-2026-142242) and has no fixed release.
  `JwtTokenValidator` now refuses anything that is not an uncompressed compact JWS
  of at most 16 KiB: JWE, `zip` headers and oversized tokens never reach the parser.
- Pipeline Studio frontend: jsdom 25 → 31 and lockfile fixes for cross-spawn and
  ws (dev and test tooling only; nothing in the shipped bundle). `npm audit` is 0.

MCP client hardening (`jaiclaw-mcp-client`, `jaiclaw-gateway`, `jaiclaw-config`). See
`docs/user/features/mcp.md` § *Using remote MCP tools from the agent*.

- **Behaviour change — flat `jaiclaw.mcp-servers.<name>` entries now connect at startup.**
  Before, only the nested `jaiclaw.mcp-servers.servers.<name>` form was bound; the flat form
  used by every example and doc was silently ignored. Review those entries before upgrading.
- **Behaviour change — client-connected servers are no longer reachable through
  `/mcp/{server}`** (REST and the hosted SSE/JSON-RPC routes) unless the entry sets the new
  `expose-via-gateway: true` (default `false`). A hidden server answers 404 exactly like an
  unknown one and is left out of `GET /mcp`. Locally hosted `McpToolProvider` beans are unaffected.
- **The `tools` allow-list is required and enforced at the provider layer.** An empty list now
  exposes nothing (it used to mean "all tools"); `tools: ["*"]` is the explicit opt-in to every
  tool. The agent bridge and the gateway both see — and can call — only allowed tools. An exposed
  server with no `tools` logs one WARN.
- **Remote tool names are validated** against `^[A-Za-z0-9_-]{1,64}$` (remote and prefixed local
  name); invalid ones are skipped with a WARN. A `tools/list` entry with no or a blank name is
  skipped instead of failing the whole connection (it threw an NPE in the HTTP, SSE and stdio
  providers).
- **Remote tool descriptions are sanitised** before reaching the model: Unicode format
  characters (zero-width, bidi), the TAG block U+E0000–U+E007F and control characters other than
  `\n`/`\t` are stripped; the text is capped at 1024 characters.
- **Changed tool definitions are flagged.** Bridged tools are fingerprinted (SHA-256 of name,
  description, input schema); a reconnect that changes an already-bridged tool logs a WARN.
- **Default `jaiclaw.mcp-client.default-tool-profiles` is now `[coding]`** (was
  `[coding, messaging]`), and `RemoteMcpToolCallback.DEFAULT_PROFILES` likewise.
- **Per-tenant access to bridged tools.** New `tenants` list on `McpServerEntry`: in
  `jaiclaw.tenant.mode=multi`, a bridged tool runs only for listed tenants (`["*"]` = all);
  others get "not available for this tenant". An exposed server with no `tenants` in multi mode
  logs a WARN. Ignored in single-tenant mode. The check uses `TenantGuard`.
- **SSE transport sends `auth-token`** as `Authorization: Bearer` on the stream `GET` and every
  `POST` (WebClient and `java.net.http`; it was dropped before), and **refuses a cross-origin POST
  endpoint** — the endpoint the server announces must match the configured url's scheme, host
  and port.
- **Less sensitive data in logs and tool results.** `Mcp-Session-Id` is logged at DEBUG (was
  INFO); HTTP error logs carry the status and at most 512 chars of body, no headers; raw SSE lines
  and payloads are logged only at TRACE; a local exception in a bridged tool reaches the model as
  `remote MCP tool '<name>' failed` (the cause is logged at WARN) instead of `e.getMessage()`.

### Fixed

- **A failed agent run no longer shows the provider's error to users.** `AgentRuntime` replied
  `"I encountered an error: " + e.getMessage()`, so a provider's error body, request id and
  sometimes a key hint reached every channel (`/api/chat`, Telegram, Slack, the WebSocket). It
  now replies with the configured `error-messages.provider-error` (model provider failures, decided
  by exception type) or `general-error`, logs the throwable at ERROR, and marks the reply
  `metadata.error = "provider" | "general"`. `/api/chat` gains an `error` field (null on success;
  status stays 200) and WebSocket `response` frames carry `"error"`; the WebSocket error frame no
  longer echoes the exception message. Per-agent and per-tenant `error-messages` overrides now
  take effect — they were configured but never used.

- **An empty user message no longer breaks the session.** `AgentRuntime.run()` and
  `runStreaming()` used to store a null or blank message in the session before calling
  the model. The model call failed, and every later turn then failed while replaying
  that message, until `new-session`. Persistent session stores kept the broken session
  across restarts. Now:
  - Input with no text and no media gets the reply `AgentRuntime.EMPTY_INPUT_REPLY`,
    without calling the model or touching the session. This covers a channel
    attachment with no caption when `jaiclaw.gateway.auto-vision` is off.
  - Blank text with media still reaches the model.
  - History replay skips stored blank user and system messages, so sessions broken
    by 1.4.0 recover without a reset.
  - The shell's `chat` command requires `--message` and answers a blank one with
    usage, instead of sending null to the agent.

## [1.4.0] — 2026-11-30

The *skill-security* release. Full notes:
[`releases/release-1.4.0.md`](releases/release-1.4.0.md).

### Changed (breaking)

- **Skills with HIGH/CRITICAL scan findings are refused at load time**
  (`jaiclaw.skills.security.mode=block`, `block-at=high` by default; `warn` /
  `off` to relax). A scanner failure also refuses in `block` mode.
- `SkillsProperties` is a four-component record (`security` added);
  `SkillLoader` gains a `(SkillEligibilityChecker, SkillScanPolicy)` constructor.

### Added

- **Skill security scanning.** `io.jaiclaw.skills.security.SkillSecurityScanner`
  (pure Java, deterministic) finds invisible Unicode (TAG / zero-width / bidi,
  payloads decoded), hidden markup, injected instructions, role spoofing,
  beacons, credential exfiltration, pipe-to-shell installs, persistence,
  encoded blobs, embedded credentials and homoglyphs in `SKILL.md` and sibling
  files. Three front ends share it: the `SkillLoader` gate, the `skill_scan`
  agent tool (CODING/FULL; workspace- and `~/.jaiclaw`-confined, symlinks never
  followed), and a Claude Code skill-pack at `core/jaiclaw-skills/skill-pack/`
  (JBang `SkillScan.java`). New bundled skill `skill-security-scan`.
  Config: `jaiclaw.skills.security.{mode,block-at,tool-enabled}`.

### Fixed

- `jaiclaw-maven-plugin` descriptor pinned to `${java.version}`: Boot 4.1.3's
  jline 3.30.13 ships Java 22 bytecode and `maven-plugin-plugin`'s auto mode
  stamped `requiredJavaVersion=22`, failing every example's `jaiclaw:analyze`.
- Pipeline Studio tests type-check under Vitest 5 (`jest-dom/vitest` entry point,
  `vitest-axe.d.ts`).

### Security

- Spring Security 7.1.3 via Boot 4.1.3: CVE-2026-59273, -59329, -59330, -59331,
  -59333 (none reachable from JaiClaw code).
- jinjava 2.8.5 pinned at the root — Embabel's 2.8.3 bundles an unrelocated
  jsoup 1.15.3 (CVE-2026-75140, CVE-2026-71497). Guava 33.8.0 (CVE-2026-102554),
  org.json 20260814 (CVE-2026-59171), jline-reader 3.30.15 (CVE-2026-77420).
- Studio frontend: js-yaml 4.3.2 (GHSA-mh29-5h37-fv8m + two DoS advisories),
  Vite 8 / Vitest 5; `npm audit` 0.
- Held: Spring AI 2.0.3 (13 CVE fixes, 2 LOW reachable) pending the Embabel
  Anthropic-SDK trial — see release notes "Deferred".

### Dependencies

- Spring Boot 4.1.2 → **4.1.3** (Framework 7.0.11, Security 7.1.3), Embabel 1.5.3
  → **1.5.4**, Groovy 5.0.8 → **5.1.3**, Playwright 1.63.0 → **1.65.1**, Copilot
  SDK 1.0.23 → **1.0.34**, LINE Bot SDK 9.15.0 → **10.2.0**, jsoup 1.23.2 →
  **1.24.1**, JJWT single-sourced at **0.13.0**, OkHttp `mockwebserver` **5.5.1**,
  surefire **3.6.1**, jacoco **0.8.16**, Node **22.23.5**. Spring AI stays at
  2.0.1; Spring Shell 4.0.4 and Spring Cloud 2025.1.5 are safe follow-ups.

## [1.3.1] — 2026-10-26

Dependency refresh; no JaiClaw API, configuration or behaviour changes. Full
notes: [`releases/release-1.3.1.md`](releases/release-1.3.1.md).

### Dependencies

- **Spring Boot 4.1.1 → 4.1.2**, **Spring Cloud 2025.1.3 → 2025.1.4**. Boot
  4.1.2 moves managed Spring Framework to 7.0.10, Spring Security 7.1.2, Jackson
  3.1.7, Netty 4.2.19. **Spring AI stays at 2.0.1**: 2.0.2 was tried and
  reverted because Embabel 1.5.3's Anthropic client gets 401s from an
  Anthropic-compatible proxy under the new Anthropic SDK (JaiClaw's own Spring
  AI path is fine). Embabel 1.5.3, Spring Shell 4.0.3 and Camel 4.23.0 are the
  latest on their lines; Boot 4.2 / Spring AI 2.1 stay blocked until Embabel
  targets Boot 4.2.

- **Apache Camel 4.21.0 → 4.23.0 (LTS)** — `camel-dependencies` 4.23.0 pins the
  same Spring Boot 4.1 / Spring AI 2.0 line we run (the root POM's 4.1.2 wins). Behaviour changes to know:
  `SSLContextParameters` defaults to TLSv1.2 minimum, `@PropertyInject` fails on
  invalid values instead of defaulting, the Jasypt starter changed its default
  algorithm, `CAMEL_COMPONENT_*` env vars now take effect. The two pipeline
  modules that hardcoded `camel-core` 4.21.0 now use `${camel.version}`.
- **Spock 2.4 → 2.5** (`groovy-5.0` classifier) and **Groovy 5.0.7 → 5.0.8**
  (what Boot manages). Spock 2.5 throws on interactions declared against `null`
  and keeps interactions alive in `cleanup`; nothing in the suite tripped.
- **fabric8 kubernetes-client 7.1.0 → 8.0.0** — Java 17 baseline, Jackson 3
  (`tools.jackson.*`, aligned with Boot 4), Vert.x 5 as the default HTTP
  transport. `jaiclaw-tools-k8s` needed no code change.
- **Drools 9.44.0.Final → 10.2.0** — DRL and KIE APIs unchanged; `drools-mvel`
  is deprecated upstream in favour of `drools-engine` (still published, kept for
  now). JDK 17+.
- **Testcontainers 1.21.4 → 2.0.5** + **testcontainers-redis 2.2.4 → 3.0.0** —
  `org.testcontainers:postgresql` is now `testcontainers-postgresql`,
  `PostgreSQLContainer` moved to `org.testcontainers.postgresql`; JUnit 4
  support removed (Spock unaffected).
- **GitHub Copilot SDK 1.0.5-01 → 1.0.23** — the generated records grew
  (`AssistantMessageEventData` 18 → 26 components), which broke positional
  construction in the specs only; they now build records by component name.
  `CopilotChatModel` and `CopilotToolMapper` needed no change.
- JJWT 0.12.6 → 0.13.0; objenesis 3.5 → 3.6; maven-surefire 3.5.5 → 3.6.0;
  maven-compiler 3.13.0 → 3.16.0; jacoco 0.8.12 → 0.8.15; JKube 1.19.0 → 1.20.0;
  central-publishing-maven-plugin 0.9.0 → 0.12.0 in root and BOM, now
  `waitUntil=validated` so `release.sh` no longer aborts at the publish-poll
  timeout; `maven-gpg-plugin` aligned to 3.2.8 in the BOM; Maven wrapper 3.9.16;
  explicit `commons-logging` versions dropped from the two CLI apps (Boot
  manages it).

### Fixed

- `jaiclaw-starter-k8s-monitor` resolved fabric8 `kubernetes-client` 7.4.1 (Vert.x
  4.5) because Spring Cloud's BOM pins it and was imported first; fabric8 is now
  managed through `io.fabric8:kubernetes-client-bom` imported ahead of Spring
  Cloud, so every consumer gets 8.0.0 / Vert.x 5.2.0.
- `jaiclaw-example-pipeline-e2e` registers `MiniMax-M2.7` as an Embabel model and
  lets `ANTHROPIC_MODEL` drive `embabel.models.default-llm`, so a MiniMax-routed
  key no longer relies on MiniMax's Claude-name mapping (which changed on their
  side and broke e2e 6g).
- `quickstart.sh` / `start.sh` pinned jar paths and image tags to
  `0.1.0-SNAPSHOT`, so every `--local` launch rebuilt the reactor and Docker
  mode asked compose for images that were never built. Both now read the
  version from `pom.xml` and export `JAICLAW_VERSION`.
- `e2e/run-e2e-tests.sh` header now states the real default scenario set.
- Scaffolder defaults (`ScaffoldMojo`, `ScaffoldMcpToolProvider`, scaffolder
  README) referenced Spring Boot 4.1.0 and pre-1.0 JaiClaw versions.

## [1.3.0] — 2026-10-07

The **fail-closed release**. Full notes: [`releases/release-1.3.0.md`](releases/release-1.3.0.md).


> **Deferred to 1.4.0:** `jaiclaw.security.default-tool-profile` flips from
> `FULL` to `MINIMAL`. 1.2.0's notes promised 1.3.0; the flip moved because
> doing it then would have removed 7 of the 8 default built-ins — most tools
> were FULL-only by accident, since `ToolDefinition`'s convenience constructors
> default the tag set to `Set.of(FULL)`. 1.3.0 retags the read-only tools so
> `MINIMAL` is a usable profile first. Set the property explicitly now.

### Fixed (critical)

- **The tool approval gate failed open.** `ExplicitToolLoop` gated on
  `approvalRequired && approvalHandler != null`, so a deployment with no
  `ToolApprovalHandler` bean executed approval-required tools with no gate at
  all. Headless deployments register no handler by default, which made
  `PROMPT_ALWAYS` *looser* than `DENY` and contradicted the documented
  `ApprovalFloor` contract ("a floor can only make approval stricter, never
  looser"); the only remaining gate was the system prompt, which a model can be
  talked past. An approval that cannot be obtained is now a denial: the loop
  returns a denial tool result naming the missing handler, so the model can
  choose another path. The same fail-open existed on the exception path — a
  throwing handler logged a warning and fell through to execution — and now
  denies as well. Both denials emit `ToolCallEndedEvent` and land in the call
  history, so they are auditable.

  **This is a behaviour change**, but only for a configuration that was already
  broken: `requireApproval` defaults to `false`, and both bundled examples that
  enable it register a `@Component ConsoleApprovalHandler`, so they are
  unaffected.

- **Approval controls were silently inert in `spring-ai` mode.** Approval gating
  is implemented by `ExplicitToolLoop` only — Spring AI's internal loop never
  consults `ToolApprovalHandler` or `approvalFloors`. Configuring a
  `PROMPT_ALWAYS` floor under the default mode therefore produced no gate and no
  error. `AgentRuntime` now emits a startup WARN when approval controls are
  configured under a non-explicit mode, or when the explicit loop has no handler
  to call. The warning is silent for every default and correctly-configured
  deployment.

- **`tool-loop.mode: explicit` sent requests with no tools and the wrong model.**
  `ExplicitToolLoop` built a generic `ToolCallingChatOptions` carrying only the
  tool callbacks. Spring AI 2.0 provider models narrow prompt options to their
  own concrete type and discard anything else — `AnthropicChatModel.createRequest`
  does `options instanceof AnthropicChatOptions ? (AnthropicChatOptions) options
  : AnthropicChatOptions.builder().build()`, then reads **both** the model name
  and the tool list back off that object. A generic options instance therefore
  took the `else` branch and every request went out with zero tools and the
  provider's fallback model. The loop now derives options from
  `ChatModel.getDefaultOptions()` via `mutate()`, preserving the provider's
  concrete type and its configured fields. Provider-agnostic: any options
  implementing `ToolCallingChatOptions` round-trips.

- **`MiniMaxThinkingFilter` stripped tools and the model name from every wrapped
  `ChatModel`, and broke streaming.** `ThinkingFilterChatModel` overrode only
  `call(Prompt)`, inheriting the `ChatModel` interface defaults for everything
  else. `getDefaultOptions()` delegates to `getOptions()`, whose default returns
  `ChatOptions.builder().build()` — empty, generic, no model, no tools — and
  `ChatClient` merges exactly that into every request, so the non-explicit path
  lost its tools too. The inherited `stream(Prompt)` default throws
  `UnsupportedOperationException("streaming is not supported")`, so the filter
  also disabled streaming on every model it wrapped. Since it wraps **all**
  `ChatModel` beans by default, this affected non-MiniMax deployments. The
  decorator now delegates `getDefaultOptions()`, `getOptions()` and `stream()`,
  filtering thinking blocks on the streaming path as well.

  Workarounds no longer needed: `tool-loop.mode: spring-ai` and
  `jaiclaw.models.minimax.filter-thinking: false`.

### Added

- **`soc2` compliance profile** — one opt-in property
  (`jaiclaw.compliance.profile=soc2`) assembles the hardened posture an SOC 2
  auditor asks to see: a tamper-evident audit chain, encryption at rest, a
  `MINIMAL` default tool profile, TLS-required-at-startup, and rate limiting.
  **The framework default is unchanged** — `profile=none` still loads zero
  compliance beans and alters no behaviour.
- **At-rest encryption is now auto-wired.** `EncryptionKeyResolver` resolves
  `jaiclaw.compliance.encryption.key` (hex or base64, 32 bytes) through the core
  `SecretsProvider` SPI and builds the first framework-supplied
  `FieldEncryptor`. `EncryptionBeanPostProcessor` then decorates `AuditLogger`
  and `TranscriptStore`. Previously these decorator classes existed with no path
  to being used short of an adopter writing their own `@Bean` — reversing the
  stance documented in `docs/user/COMPLIANCE.md`. Declaring your own
  `FieldEncryptor` still wins via `@ConditionalOnMissingBean`. Startup **aborts**
  when `encrypt-at-rest` is on and no key resolves.
- **`HashChainedAuditLoggerBeanPostProcessor`** — wraps the `AuditLogger` bean
  when `audit-hash-chain` is set, ordered to nest outside the encryption
  decorator so the chain covers ciphertext.
- Two new effective flags: `jaiclaw.compliance.effective.audit-hash-chain` and
  `…​.encrypt-at-rest`.
- **`docs/compliance/soc2.md`** — CC1–CC9 + C1 criterion mapping, with the
  framework/adopter/organisational split made explicit. Documents the two things
  the framework deliberately does **not** claim: prompt redaction (the
  `PromptRedactor` SPI has no framework call sites) and truncation detection
  (the hash chain catches modification and reordering, not a deleted tail).
  `docs/user/COMPLIANCE-HOWTO.md` gains a matching Path D.

### Changed

- `ComplianceEnvironmentPostProcessor` now sets two properties outside its own
  namespace — `jaiclaw.security.default-tool-profile=MINIMAL` and
  `jaiclaw.security.rate-limit.enabled=true` — following the existing
  `require-https` precedent. Both are set **only when the operator has not set
  them**, so an explicit value always survives the profile.

### Security

- **Discord verified nothing.** No Ed25519 check and no config flag, while still
  answering Discord's PING challenge — the endpoint passed the developer-portal
  setup check *and* accepted forged interactions. Now verifies
  `X-Signature-Ed25519` over `timestamp || body` before parsing and before PING,
  and rejects a signed timestamp more than five minutes from now (replay
  window, matching the Slack verifier). `jaiclaw.channels.discord.verify-signature`
  + `public-key`; webhook mode refuses to start with the flag on and no key.
- **Slack and Telegram failed open on a blank secret** even with the verify flag
  on — the likely state after enabling `security-hardened` without setting the
  secrets. Both now return 401.
- **LINE** used `String.equals` for signature comparison; now `MessageDigest.isEqual`.
- **`/actuator/jaiclaw-estop` is off by default** and role-guarded
  (`jaiclaw.gateway.admin.estop.{endpoint-enabled,role}`); a blank role denies;
  enabling it under `security.mode=none` without a role refuses to start.
- **Chat approval hardened after the 2026-10-01 security review** (findings
  1.1–1.5, each pinned by a spec): every request carries a code the approver must
  quote back (`yes K7Q4`) so an answer is bound to the question it was read
  against; several requests coexist per conversation and nothing supersedes
  anything (bounded at 20); approvers may carry a `user-id` checked against
  `platformData["sender_id"]`, which Telegram, Slack and Discord now publish
  (fail-closed when absent, startup WARN when unset); the lookup key carries no
  tenant, because the reply filter runs before tenant resolution and a
  tenant-scoped key could never match; the vocabulary is `yes approve approved
  confirm confirmed` / `no deny denied reject rejected cancel abort stop refuse
  veto` — `ok`, `sure`, `go`, `y` are no longer consent.
- **CVEs cleared:** CVE-2025-59288 (Playwright → 1.63.0), CVE-2020-29582
  (kotlin-stdlib-common via okio → 3.18.2, artifact gone), CVE-2026-42582
  (netty-codec-http3 — fixed by dropping the Netty pin that dragged 15 artifacts
  backwards onto a mixed 4.1/4.2 classpath; suppression deleted). CVE-2026-6860
  (Vert.x, fabric8 transport only) suppressed with reachability evidence and an
  expiry. `failBuildOnCVSS=7.0` and the suppression file now live in the POM; a
  new `security` Maven profile binds the scan to `verify`.

### Added (approval, profiles, secrets)

- **Approval over chat** — `ChatApprovalHandler` + `ApprovalReplyFilter` +
  `PendingApprovalRegistry` + `ApprovalReplyParser`; opt-in via
  `jaiclaw.approval.chat.enabled` with `approvers[].{channel-id,account-id,peer-id,user-id}`.
  The first `ToolApprovalHandler` that uses the SPI's asynchronous contract.
- **Per-tool approval timeouts** with `on-timeout: deny|approve` (deny unless
  typed), and a top-level **`auto-approve`** switch that a `DENY` floor still wins
  over. `jaiclaw.agent.agents.<name>.tool-loop.approval`.
- **`MINIMAL` and `WEBHOOK_SAFE` are usable profiles.** `WEBHOOK_SAFE` granted
  nothing — no tool carried the tag. Read-only tools retagged: `file_read`,
  `web_search`, `web_fetch`, ASCII rendering, read-only task and wiki tools.
- **`CachingSecretsProvider`** — 1Password lookups cached (misses too, since
  `SecretsPropertySource` answers every property lookup); `refresh()` finally
  does something and refreshes the delegate before clearing the cache. A missing
  `op` binary is reported at startup instead of yielding silent `${...}`.
- **`AuditChainVerifier`** runs `verifyChain()` per tenant on a schedule
  (`jaiclaw.compliance.audit.verify.interval`, daily); it previously had zero callers.
- `GatewayMessageFilter.setDownstream` + `FilteredGatewayLifecycle` chain
  composition, so several filters coexist (`@Order`).
- `DiscordConfig.builder().publicKey(..).verifySignature(..)`.

### Fixed

- **`runtime: EMBABEL` pipeline stages failed from a Spring Boot fat jar** with
  `ClassNotFoundException` for the application's `@Action` types: Embabel's
  `JvmType` resolves types through the thread context class loader, and
  `ForkJoinPool.commonPool` / Camel SEDA threads carry the JDK app loader.
  Present in 1.2.0 (reproduced against the released jar). `EmbabelInvocations`
  pins the TCCL for every invocation.
- `jaiclaw-example-pipeline-e2e` fed `ANTHROPIC_MODEL` (wire name) into
  `embabel.models.default-llm` (registry name) and refused to start with a
  MiniMax-routed key.
- CI: unit tests ran offline after a `-DskipTests` compile and failed before any
  spec; the Central publish workflow had no Maven server credentials.

### Removed / Deprecated

- `ToolProfileHolder.getOrDefault()` removed (deprecated `forRemoval` in 1.2.0).
- `DiscordConfig`'s five-argument constructor deprecated — it can only produce
  `verifySignature=false`.

### Dependencies

Spring Boot 4.1.0 → **4.1.1**, Spring AI 2.0.0 → **2.0.1**, Embabel 1.5.0 →
**1.5.3**, Spring Shell 4.0.2 → **4.0.3**, Spring Cloud 2025.1.2 → **2025.1.3**,
Playwright 1.49.0 → **1.63.0**, okio pinned **3.18.2**, Netty **unpinned**
(follows Boot: 4.2.17), jsoup 1.22.2 → **1.23.2**, PDFBox 3.0.7 → **3.0.8**,
dependency-check-maven 12.1.0 → **13.0.0**. No new runtime dependencies.

## [1.2.0] — 2026-09-18

The security and identity release. Published to Maven Central.

### Fixed (critical)

- **Tenant context could be established from an unverified JWT.**
  `JwtTenantResolver` scraped the tenant claim from a base64 payload without
  verifying the signature, and was auto-wired into the resolver chain used by
  `/api/chat`, `/mcp/*` and `/v1/chat/completions`. In the default `api-key`
  mode no JWT-validating filter exists, so an attacker needed only to omit a
  valid signature to name another tenant. Removed in favour of
  `SecurityContextTenantResolver`, which reads the validated principal.
- **Tool authorization failed open.** `ToolProfileHolder.getOrDefault()`
  returned `FULL` when unset — every request in api-key mode, every
  channel-originated message, and the `permitAll` `/webhook/**` path. Agents
  ran with shell, filesystem and browser access.

### Added

- **`jaiclaw-security-oidc`** — OAuth 2.0 / OIDC resource server, opt-in via
  `jaiclaw.security.mode=oidc`. Provider-agnostic.
- **API key store** (`jaiclaw.security.api-keys[]`) — one key binds to exactly
  one tenant and one role; constant-time SHA-256 indexed lookup.
- **RFC 9728 protected-resource metadata** plus the `WWW-Authenticate` pointer,
  for MCP client discovery.
- **Verified channel identity** — a PKCE ceremony binding a channel user to an
  external identity, with a dual-read migration for per-user AgentMind state
  and GDPR erasure that spans linked channels.

### Changed (breaking)

- `api-key` + multi-tenant now requires a tenant header (401 absent, 403
  mismatch). Single-tenant unaffected.
- `JwtTenantResolver` removed.
- `ToolProfileHolder.getOrDefault()` deprecated for removal.

### Fixed (build)

- **46 auto-configuration registrations were absent from git.** A bare
  `META-INF/` ignore rule matched `src/main/resources/META-INF`, so on a fresh
  clone `jaiclaw-security`'s auto-config never registered — the build
  succeeded and the beans simply never appeared.
- **14 modules were missing from the BOM**, including the new OIDC module.
- Non-interactive CLI commands ignored their arguments; `jaiclaw version`
  could report a different jar than the one it ran.

### Added (patch — landed on `main`, ships in 1.0.1)

- **`install.sh` auto-falls-back to build-from-source when Nexus is
  missing the requested version's CLI fat jar.** Previously the
  installer failed hard on a 404 (or a corrupt payload — Nexus can
  return 200 with an HTML error page in some misconfigured proxy
  setups). Now it prints a warning and delegates to the same code
  path as `--from-source`, pinning `JAICLAW_REF` to the matching git
  tag (`v${JAICLAW_VERSION}`) so it builds the same version the
  adopter asked for — not whatever's currently on `main`. SNAPSHOT
  versions fall back to `main` (they have no git tag). Preserves an
  operator-supplied `JAICLAW_REF` or `JAICLAW_SOURCE_DIR`. Requires
  Java 21 + git on the host — the same prereqs as the existing
  `--from-source` mode.
  - Motivating case: `curl -fsSL https://jaiclaw.io/install.sh | bash`
    against 1.0.0 hit a 404 on `jaiclaw-cli-1.0.0-exec.jar` (see next
    bullet). The auto-fallback now clones the `v1.0.0` tag and builds
    locally, adding ~2 min but keeping the one-liner promise.

### Planned for 1.0.1 (patch release)

- **Republish `jaiclaw-cli-1.0.0-exec.jar` under the 1.0.1 tag.** Nexus
  silently dropped the 158 MB fat jar during the 1.0.0 deploy — the
  Maven client reported `Uploaded to taptech-repo: ... (158 MB at 9.1
  MB/s)` for the artifact but subsequent `curl -I` returns HTTP 404.
  Root cause TBD (Nexus blob-storage quota, nginx body-size limit,
  or Nexus policy hook — needs admin-side inspection). Because
  1.0.0 is a release tag with immutability, the fix ships as 1.0.1.
  See [`docs/issues/nexus-1.0.0-exec-jar-missing.md`](docs/issues/nexus-1.0.0-exec-jar-missing.md).
  The `install.sh` auto-fallback (above) masks the adopter-facing
  impact for now.
- **Rate limiting opt-out default** (security SEV-003 from UAT).
- **`GdprController` framework-level authz** (security SEV-002).
- **`OnboardResult.bindAddress` default → 127.0.0.1** (security
  SEV-004).
- **`mode: none` example config warnings** (security SEV-001, docs).
- **`jsoup` version alignment** in root `dependencyManagement`.
- **`camel.version` promotion** to root `<properties>` (DRY).

## [1.0.0] — 2026-07-25

**Spring Boot 4 line-swap release.** Distribution: TapTech Nexus
(`https://tooling.taptech.net/repository/maven-releases/`). Maven Central
publication follows Embabel 2.0.0 GA to Central (Embabel currently ships
`2.0.0-SNAPSHOT`; Central rejects SNAPSHOT deps).

See [`releases/release-1.0.0.md`](releases/release-1.0.0.md) for the full
breaking-changes catalogue, dependency table, migration guide, and
verification summary. See [`releases/uat-1.0.0.md`](releases/uat-1.0.0.md)
for the pre-release UAT sweep (reactor 8474/0/0/10, all 7 e2e skills,
inline fixes).

### Framework stack — every Tier-1 major bumped in one bundle
- Spring Boot 3.5 → **4.1.0**
- Spring Framework 6.2 → **7.0**
- Spring AI 1.1.7 → **2.0.0**
- Spring Shell 3.4 → **4.0** (full annotation-model rewrite)
- Spring Security 6 → **7** (lambda-DSL, `EnableWebSecurity` requirement)
- Spring Cloud 2025.0 → **2025.1** (Oakwood)
- Spring Batch 5 → **6**
- Apache Camel 4.18 (LTS) → **4.21** (first Boot-4 line)
- Jackson 2 → **3** (new `tools.jackson.*` namespace)
- Spock 2.4-groovy-4.0 → **2.4-groovy-5.0**
- Groovy 4.0 → **5.0**
- Testcontainers 1.x → **2.x**
- JKube 1.17 → **1.19**
- Drools 9.44 → **10.1**
- Embabel Agent 0.5.0 → **2.0.0-SNAPSHOT** (Boot-4 line)
- Java 21 stays the runtime baseline (Boot 4 minimum is 17).

### New modules in 1.0.0 (previously untracked; now first-class in the release)
- `apps/jaiclaw-pipeline-studio` — React 19 Flow SPA + Java autoconfig
- `extensions/jaiclaw-github-copilot` — Spring AI ChatModel adapter over
  the official `copilot-sdk-java`
- `extensions/jaiclaw-pipeline-authoring` — draft store + REST + MCP +
  lifecycle manager + role-guarded authz
- `extensions/jaiclaw-pipeline-dashboard` — read-only vanilla HTML
  status page
- `extensions/jaiclaw-pipeline-processors` — 15 baseline stage
  processors + 7 AI presets + 6 Camel URI templates
- `extensions/jaiclaw-session-redis` — Redis-backed `SessionManager`
- `extensions/jaiclaw-web-errors-{core,mvc,webflux}` — framework
  default web exception handlers

### BREAKING — see release notes for full details
- Every Tier-1 major above imposes upstream breaking changes on adopter
  code (Shell 4 annotation model, Jackson 3 namespace, Spring Security 7
  lambda-DSL, Spring Batch 6 package moves, Spring AI 2.0 property
  renames).

## [0.9.3] — 2026-07 (Maven Central, last of the pre-1.0 line)

See `releases/release-0.9.3.md` for the compliance substrate ship
(GDPR + HIPAA orchestration, 12 SPIs, `/api/gdpr/*` REST surface).

## [0.9.2] — earlier

See `releases/release-0.9.2.md`.

---

## Historical entries (pre-1.0 development log)

The remaining sections below are the pre-1.0 development log from the
0.8.0 → 0.9.0 → 1.0.0 arc, preserved for continuity. `[Unreleased]`
banners in these older sections refer to the state at the time they
were written, not the current tip.

## [Prior 0.7.1-SNAPSHOT log — pre-0.8.0]

In progress at the time in the `0.7.1-SNAPSHOT` line (heading to
**0.8.0** — hard-break release; see `docs/MIGRATION-0.8.md`).

### Added (0.8.0, additive — no migration required)

- **API stability program.** Three new annotations under
  `io.jaiclaw.core.api` — `@Stable`, `@Experimental`, `@Internal` —
  classify every public top-level type by support promise. Headline
  surfaces (`ToolCallback`, `ToolDefinition`, `TenantGuard`,
  `ChannelAdapter`, `WebhookSignatureUtil`, the tenant context
  primitives) carry `@Stable`. The Phase 3 additions (`HookEvent`,
  `TypedToolCallback`, `SchemaBuilder`, `@ToolParameter`,
  `AbstractChannelAdapter`, `PluginApi`, `JaiClawPlugin`) carry
  `@Experimental`. Plugin SDK internals (`HookRunner`,
  `PluginApiImpl`, `PluginRegistry`, `PluginDiscovery`) carry
  `@Internal`. New `ApiStabilityMarkerSpec` (16 cases) locks the
  policy at build time. See `docs/MIGRATION-0.8.md` § P3.5.
- **JSpecify nullability.** The audit-flagged public packages
  (`io.jaiclaw.core.api`, `io.jaiclaw.core.tool`,
  `io.jaiclaw.core.tool.param`, `io.jaiclaw.core.tool.schema`,
  `io.jaiclaw.core.hook.event`, `io.jaiclaw.core.tenant`) declare
  `@NullMarked` package-info so IDE nullability inspections work
  out-of-the-box for adopters.
- **Typed tool parameters.** New types under
  `io.jaiclaw.core.tool.schema` (`SchemaBuilder`, `FieldSpec`) and
  `io.jaiclaw.core.tool.param` (`@ToolParameter`, `ParameterBinder`,
  `SchemaInferrer`, `TypedToolCallback<P>`) let tool authors describe a
  tool's parameters with an annotated Java record. The schema and the
  binding both derive from the record, eliminating the
  hand-written-JSON-Schema-block + `requireParam(...)` boilerplate
  that the audit called out. Built-in `WebFetchTool` is migrated as
  the canonical example. The legacy untyped `ToolCallback` SPI keeps
  working unchanged. See `docs/MIGRATION-0.8.md` § P3.2.

### Breaking changes (0.8.0)

- **Legacy naming dropped.** Three small naming-consolidation moves
  as part of the audit-flagged JaiClaw / JClaw / jclaw cleanup:
  - `ApiKeyProvider` no longer documents the legacy `jclaw_ak_`
    prefix as accepted. Operators with stored `jclaw_ak_...` keys
    should regenerate.
  - `ProjectScanner` (jaiclaw-prompt-analyzer) no longer falls back
    to `jclaw:` as a config root key. Use `jaiclaw:`.
  - Three orphan `.iml` files removed from the working tree
    (already in `.gitignore`).
  See `docs/MIGRATION-0.8.md` § P3.5.
- **`AbstractChannelAdapter` base class.** The 10 built-in channel
  adapters (Telegram, Slack, Discord, Email, SMS, Signal, Teams,
  Google Chat, LINE, Matrix) all extend a new common base in
  `io.jaiclaw.channel.AbstractChannelAdapter`, which final-implements
  lifecycle (`start`/`stop`/`isRunning`), identity
  (`channelId`/`displayName`/`platformLimits`), and outbound chunking
  against `PlatformLimits.maxTextLength()`. Subclasses now implement
  three hooks: `doStart()`, `doStop()`, `doSend(ChannelMessage)`.
  Inbound dispatch goes through `dispatchInbound(...)`. New
  `io.jaiclaw.channel.util.WebhookSignatureUtil` consolidates HMAC
  webhook signature verification (Slack/Telegram migrate to it; LINE
  keeps Base64 locally). Custom channel adapters need a small migration
  — see `docs/MIGRATION-0.8.md` § P3.3.
- **Typed hook events.** The plugin SDK's hook API migrated from
  `HookName` enum + `HookHandler<E, C>` to a sealed `HookEvent`
  hierarchy (16 events under `io.jaiclaw.core.hook.event`) +
  `HookHandler<E extends HookEvent>`. `PluginApi.on(...)` is now keyed
  by event class. The `HookName` enum is removed; every in-repo plugin
  (`ObservabilityPlugin`, `TelegramDocStorePlugin`,
  `TelegramSubscriptionPlugin`, `ResearchAssistantPlugin`,
  `CodeScaffolderPlugin`, `DataPipelinePlugin`,
  `IncidentResponderPlugin`) migrated. The 18-line
  `extractString`/`extractBoolean` casting helpers the audit flagged
  are gone — typed accessors replace them. See
  `docs/MIGRATION-0.8.md` § P3.1 for the full diff.
- **`JaiClawAutoConfiguration` monolith removed.** The 782-LOC
  `io.jaiclaw.autoconfigure.JaiClawAutoConfiguration` is replaced by seven
  domain-scoped auto-configs (`Http`, `Tenant`, `Tools`, `Plugin`,
  `Memory`, `Skills`, `Agent`). Adopters referencing the monolith via
  `@AutoConfigureAfter`, `spring.autoconfigure.exclude`, or `@Import` must
  switch to `JaiClawAgentAutoConfiguration` (the last entry in the new
  DAG). Bean names and types are unchanged — most apps are unaffected.
  See `docs/MIGRATION-0.8.md` § P3.4 for the full diff.

### Added

- Multi-tenant isolation hardening: 6 in-memory stores keyed by
  `TenantGuard.resolveStorageKey(...)`; 3 async paths
  (`SubscriptionExpiryScheduler`, `JsonlCallStore`, `CallManager`)
  wrap with `TenantContextPropagator`; opaque-default WARN on
  `jaiclaw.tenant.default-tenant-id="default"`; optional strict-mode
  validation flag; `TenantIsolationGuardSpec` regression guard scans
  the audited modules.
- `JaiClawSecurityNoneModeHeadersSpec` — proves `mode=none` chain emits
  HSTS / X-Frame-Options / Referrer-Policy / X-Content-Type-Options.
- Governance files: `CONTRIBUTING.md`, `SECURITY.md`,
  `CODE_OF_CONDUCT.md`, GitHub issue/PR templates, `CHANGELOG.md`.
- **JaCoCo line-coverage gate (P3.6).** Root POM declares JaCoCo
  0.8.12 in `pluginManagement` with three executions
  (`prepare-agent` / `report` / `check`). Five audit-flagged modules
  opt in and now enforce ≥ 40% line coverage at `mvn verify`:
  `jaiclaw-core` (57.5%), `jaiclaw-config` (50.2%),
  `jaiclaw-subscription` (40.8%), `jaiclaw-tasks` (42.6%),
  `jaiclaw-docstore` (54.8%). New specs in `jaiclaw-config`
  (`ConfigurationDefaultsSpec`, `ConfigurationBuildersSpec`,
  `TenantEnvLoaderSpec`, `TenantAgentConfigServiceSpec`) and
  `jaiclaw-docstore` (`DocStoreEntrySpec`, `AnalysisResultSpec`,
  `InMemoryDocStoreRepositorySpec`, `JsonFileDocStoreRepositorySpec`)
  drive the lift.
- **Production deployment guide (P3.7).**
  `docs/user/PRODUCTION-DEPLOYMENT.md` — K8s manifests, minimal Helm
  values, secrets, the five `JaiClawObservations` metrics + the
  `/actuator/pipelines` endpoint, Prometheus scrape config, health
  probes, resource sizing, `security-hardened` profile, AWS/GCP/Azure
  notes, runbook with the six most common production failure modes.
- **Strategy + roadmap docs (P3.8).** `docs/POSITIONING.md` —
  when to pick JaiClaw vs Spring AI / LangChain4j / Embabel-alone, plus
  the five differentiators. `docs/ROAD-TO-1.0.md` — what's `@Stable`
  today, what's still `@Experimental`, and the empirical gates between
  0.8 → 0.9 → 1.0.
- **WebSocket handler registration (e2e pre-release fix).**
  `JaiClawGatewayAutoConfiguration` now registers
  `WebSocketSessionHandler` against a configurable URL path via a new
  nested `JaiClawWebSocketConfiguration` (`@EnableWebSocket` +
  `WebSocketConfigurer`). Prior to 0.8.0 the handler was created as a
  bean but never bound — `/ws/session/{sessionKey}` silently returned
  404. Two new properties expose the path and origin policy:
  `jaiclaw.gateway.websocket.path` (default `/ws/session/**`) and
  `jaiclaw.gateway.websocket.allowed-origin-patterns` (default `*`,
  production deployments should set to explicit origins).
  `JaiClawWebSocketConfigurationSpec` locks the behaviour.

### Changed

- `jaiclaw-bom` Spring AI version synced to **1.1.7** (was 1.1.4 —
  consumers of the BOM previously got a different version than the
  framework was built against).
- `mode=none` security chain now applies the same response headers as
  `api-key` and `jwt` modes (`JaiClawSecurityAutoConfiguration.NoneSecurityConfiguration`).
- `ShellExecTool` command logging dropped from INFO to DEBUG — prevents
  secrets in shell args from landing in default-level production logs.
- `extensions/jaiclaw-rules`: XStream pinned to **1.4.21** (Drools
  transitive was 1.4.20); **mxparser excluded** outright across all
  Drools artifacts. Closes the CVE chain attributed to mxparser 1.2.2
  (CVSS up to 9.9) without forcing a Drools major-version bump.

### Removed

- Tracked `feature-parity-report.md` files at the repo root and under
  `docs/backlog/` (regenerated artifacts; now in `.gitignore`).

## [0.7.1] - 2026-06-10

### Added

- **Pipeline UX overhaul (Phase A–F)**: startup validator with
  "did-you-mean?" suggestions, `{{input}}` and `{{pipeline.*}}`
  template variables, `.then()` DSL alias, `PipelineExecutionTracker`
  exposed via `/actuator/pipelines`, `PipelineGateway` +
  `POST /api/pipelines/{id}/trigger`, per-file YAML loader at
  `jaiclaw.pipeline.locations.patterns[]`.
- **Real CRON expressions** for `TriggerType.CRON` via
  `quartz://jaiclaw-pipelines/<id>?cron=<URL-encoded>`. Requires
  `camel-quartz-starter`.
- **Six new pipeline example apps** under `jaiclaw-examples/`:
  `support-triage-pipeline`, `invoice-processor`,
  `aiops-incident-responder`, `competitive-intel-briefing`,
  `sales-enrichment-pipeline`, `contract-reviewer`, plus the
  `pipeline-e2e` fixture and **scenario 6** in the e2e runner.

### Changed

- **`jaiclaw-pipeline` is now opt-in.** `jaiclaw.pipeline.enabled`
  defaults to `false`. Set it to `true` and configure at least one
  source (`pipelines[]`, `locations.patterns[]`, or a
  `JaiClawPipeline` code bean) or the app fails fast at startup.
- Hyphenated stage names now work in placeholders
  (`{{stages.classify-and-sentiment.output}}`).

See [releases/release-0.7.1.md](releases/release-0.7.1.md) for the
full per-phase walkthrough and the `PipelineDefaults.deadLetterUri`
configuration reference.

## [0.7.0] - 2026-06-06

### Added

- **Composite tool profiles** — `CompositeToolProfile` in
  `jaiclaw-core`, `CompositeToolProfileRegistry` in `jaiclaw-config`.
  Define named compositions in YAML with `profiles: [...]` plus
  `include` / `exclude` overrides for per-agent tool access control.
- OWASP dependency-check plugin in `pluginManagement` for repeatable
  CVE scanning against the NVD database.

### Security

- Dependency CVE remediation: upgraded Apache Camel, Netty, Tomcat,
  Log4j, and Spring Cloud to patch 122 known CVEs identified via the
  OWASP scan.

See [releases/release-0.7.0.md](releases/release-0.7.0.md).

## [0.6.0] - 2026-06-02

### Added

- **4 new channel adapters**, bringing the total to 11 messaging
  platforms: WhatsApp Business API (`jaiclaw-channel-whatsapp`),
  Google Chat (`jaiclaw-channel-googlechat`), LINE
  (`jaiclaw-channel-line`), Matrix (`jaiclaw-channel-matrix`).
- **10 new extension modules**: observability (Micrometer/OTLP), web
  search, model catalog, memory wiki, task management, video
  generation, and more.

### Fixed

- `mode=none` NPE resolved.
- Embabel auto-configuration made fully opt-in (must add
  `jaiclaw-starter-embabel` to pull in Embabel beans).
- Various stale workarounds removed during the security-hardening
  sweep.

See [releases/release-0.6.0.md](releases/release-0.6.0.md).

## [0.5.0] - 2026-05-28

### Added

- **`jaiclaw-email` extension**: SMTP2Go-backed email sending,
  `EmailMcpToolProvider`, `jaiclaw-starter-email` starter.
- **`jaiclaw-rules` extension**: Drools 9.44 rule engine —
  `RuleExecutionService`, classpath/filesystem/URL rule loaders,
  `SECTION_RULES` tool-catalog entry, `jaiclaw-starter-rules` starter.
- New example apps: `procurement-approval`, `support-triage`,
  `tax-advisor`, `onboarding-intake`.

### Changed

- Spring AI upgraded to **1.1.7** (from 1.1.4). Resolves CVE-2026-41863
  and pulls in updated model support across all Spring AI providers.

See [releases/release-0.5.0.md](releases/release-0.5.0.md).

## [0.4.0] - 2026-05-18

Release notes not retained in-repo before 0.5.0; see git tag for the
diff. Highlights from `git log v0.3.0..v0.4.0`:

- Continued OpenClaw parity work — additional skill plumbing,
  expanded MCP support.

## [0.3.0] - 2026-05-15

Initial public-shaped release. Establishes the core module split
(`jaiclaw-core`, `jaiclaw-tools`, `jaiclaw-agent`, `jaiclaw-skills`),
the first 7 channel adapters, and the gateway / shell apps.

## [0.1.0] - 2026-04-22

Initial commit of the JaiClaw port of OpenClaw. Java 21 / Spring Boot
3.5 / Spring AI / Embabel.

---

[Unreleased]: https://github.com/glawson6/jaiclaw/compare/v1.3.1...HEAD
[1.3.1]: https://github.com/glawson6/jaiclaw/compare/v1.3.0...v1.3.1
[1.3.0]: https://github.com/glawson6/jaiclaw/compare/v1.2.0...v1.3.0
[0.7.1]: https://github.com/glawson6/jaiclaw/compare/v0.7.0...v0.7.1
[0.7.0]: https://github.com/glawson6/jaiclaw/compare/v0.6.0...v0.7.0
[0.6.0]: https://github.com/glawson6/jaiclaw/compare/v0.5.0...v0.6.0
[0.5.0]: https://github.com/glawson6/jaiclaw/compare/v0.4.0...v0.5.0
[0.4.0]: https://github.com/glawson6/jaiclaw/compare/v0.3.0...v0.4.0
[0.3.0]: https://github.com/glawson6/jaiclaw/compare/v0.1.0...v0.3.0
[0.1.0]: https://github.com/glawson6/jaiclaw/releases/tag/v0.1.0
