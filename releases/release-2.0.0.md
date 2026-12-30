# JaiClaw 2.0.0

**Release date:** 2026-12-30

> **Where to get it:** TapTech Nexus now. Maven Central is pending: Central blocked the upload
> because the `io.jaiclaw` namespace is over its monthly file-count limit. The same tag is
> published there once Sonatype raises the limit.

2.0.0 is a major release. It makes JaiClaw secure by default and removes several
public constructors, which semver puts in a major version. Read
[`docs/MIGRATION-2.0.md`](../docs/MIGRATION-2.0.md) before upgrading.

## Highlights

- **Secure by default.** The caller's tool profile is now enforced, and the default is
  `MINIMAL`. `shell_exec` no longer runs `sh -c`, kubectl is read-only, the starter
  brings `jaiclaw-security` (API key), and webhook signatures are verified. This closes
  all eight HIGH findings of the 2026-11-16 review and SEV-063 to SEV-067.
- **The MCP client is hardened.** A remote server's tools reach the agent only through an
  explicit allow-list. Tool names are validated, descriptions sanitised, and changed
  definitions flagged. Access is per tenant.
- **Reminders and calendar.** There is a new `jaiclaw-calendar-api` model and SPI module
  and a `jaiclaw-reminders` client, and calendar tools are tagged with tool profiles.

## Two things that never worked before

Adopters relied on both of these, and 2.0.0 fixes both:

1. **The tool profile was never enforced.** Before 2.0.0 the request profile (the
   default, the JWT/OIDC role mapping and the webhook clamp) was carried but never
   applied, so every caller saw every tool.
2. **`jaiclaw.security.jwt.*` and `jaiclaw.security.role-mapping.*` did not bind on
   Spring Boot 4.** An extra public constructor on `JaiClawSecurityProperties` made the
   binder skip them. JWT secrets, issuers and role mappings set in YAML were silently
   ignored.

## New modules

| Module | Purpose |
|---|---|
| `jaiclaw-mcp-client` | outbound MCP client, split out of `jaiclaw-gateway` (the `io.jaiclaw.gateway.mcp` package is unchanged) |
| `jaiclaw-calendar-api` | calendar, task and reminder model, plus the `CalendarProvider` and `ReminderProvider` SPIs |
| `jaiclaw-reminders` + `jaiclaw-starter-reminders` | reminder dispatcher and the optional agenda, overdue and weekly-review jobs |
| `jaiclaw-channel-macos` | outbound-only macOS notification channel |

Guides: [Reminders](../docs/user/REMINDERS.md), [Calendar API](../docs/user/CALENDAR-API.md),
[macOS notification channel](../docs/user/MACOS-NOTIFICATION-CHANNEL.md).

## Breaking changes

[`docs/MIGRATION-2.0.md`](../docs/MIGRATION-2.0.md) covers each change and how to opt
out. In summary:

- The default tool profile is `MINIMAL`, and it is enforced. `default-tool-profile: FULL`
  restores the old behaviour and logs a WARN.
- `shell_exec` refuses shell syntax unless `jaiclaw.tools.exec.allow-shell-syntax: true`.
  kubectl is read-only unless `kubectl.policy` is set.
- `jaiclaw-spring-boot-starter` depends on `jaiclaw-security`. `mode: none` logs a WARN
  and fails when `jaiclaw.security.production=true`.
- Webhook verification is on for Telegram, Slack, LINE and Discord Interactions. A
  webhook channel without its secret fails at startup. `mask-bot-token` defaults to
  `true`.
- Cron-manager jobs run at the lowest of the requested profile, the caller's profile
  and `jaiclaw.cron.manager.max-tool-profile` (default `MESSAGING`).
- MCP client: a remote server's tools need `expose-to-agent: true` and a non-empty
  `tools` list. Bridged tools default to the `coding` profile.
- Messaging MCP is authenticated, role-gated and tenant-scoped.
- Removed or narrowed constructors: `CronJob` (use `CronJob.builder()`),
  `McpServerEntry` (use `McpServerEntry.of(...)`), `ExecPolicyConfig`,
  `HttpTriggerProperties`, `MessagingMcpToolProvider`, and
  `ChannelsProperties.TelegramProperties` (now private).
- **Published artifacts:** the examples and the runnable apps (`jaiclaw-gateway-app`,
  `jaiclaw-shell`, `jaiclaw-cron-manager-app`) are no longer published to Maven Central (use
  the container images), and the BOM no longer lists `jaiclaw-gateway-app` or `jaiclaw-shell`.
- Calendar model classes moved to `jaiclaw-calendar-api`. Their packages are unchanged,
  and `jaiclaw-calendar` still brings them in transitively.

## Dependency updates

- Spring Boot 4.1.3 → 4.1.4 (Framework 7.0.12, Security 7.1.4)
- Spring AI 2.0.1 → 2.0.4 and Embabel 1.5.4 → 1.5.6, updated together
- Spring Cloud 2025.1.4 → 2025.1.6; Spring Shell 4.0.3 → 4.0.4 (jline 3.30.17)
- OpenTelemetry 1.62.0 → 1.69.1; `plexus-utils` 3.5.1 → 3.6.1 (`jaiclaw-maven-plugin`)

## Bug fixes

- `jaiclaw-maven-plugin` now resolves from TapTech Nexus: its dependencies
  `jaiclaw-prompt-analyzer` and `jaiclaw-project-scaffolder`, and five other libraries, were
  never deployed there.

- A failed agent run replies with the configured error sentence, never the provider's
  exception text. `/api/chat` carries an `error` field.
- An empty user message no longer breaks the session.
- `jwt.*` and `role-mapping.*` bind again. `@ConfigurationProperties` records now have
  exactly one public constructor, and specs check this.

## Security fixes

- 2026-11-16 review: SEV-001 to SEV-008 (all HIGH), plus SEV-063 to SEV-067.
- CVEs: OpenTelemetry CVE-2026-118259, `plexus-utils` CVE-2025-67030, and the Spring
  advisories of 2026-12-17 (Boot 4.1.4, Cloud 2025.1.6). The jline issue is fixed via
  Shell 4.0.4.
- JWTs are screened before JJWT parses them, which works around JJWT's
  decompression-size issue until a fixed JJWT is released.
- CI: an OSV dependency gate (keyless) and a jsoup duplicate-classes guard.
  dependency-check still needs the `NVD_API_KEY` secret.
