# Migrating to JaiClaw 2.0

2.0.0 closes the eight HIGH findings that had been open since the 2026-11-16 security review.
Most of them were unsafe defaults, so several defaults change. Each section below says what
changed, who is affected, and the one-line way to keep the old behaviour where one exists.
Single-tenant apps that already ran with API keys and narrow tool sets are mostly unaffected.

Check these first:

1. [Tool profile is MINIMAL and enforced](#1-tool-profile-is-minimal-and-now-enforced) — gateway traffic loses FULL-only tools.
2. [The starter brings security](#4-the-starter-brings-security-api-key-by-default) — servlet apps now need `X-API-Key`.
3. [`shell_exec` has no shell](#2-shell_exec-runs-commands-without-a-shell) — pipes, redirects and `sh -c` are refused.

---

## 1. Tool profile is MINIMAL and now enforced

**What changed.** `jaiclaw.security.default-tool-profile` defaults to `MINIMAL` (was `FULL`). More
importantly, the caller's tool profile is now *enforced*: the tools offered to the model are the
agent's configured tools intersected with the request's profile. Before 2.0.0 the request profile
was carried but never applied, so the default, the JWT/OIDC role mapping and the webhook
`WEBHOOK_SAFE` clamp did not actually limit anything.

**Who is affected.** Everything routed through `GatewayService`: REST, WebSocket, channel bots,
pipeline and Camel agent stages, MCP `agent_chat`. A custom tool built with the 4-argument
`ToolDefinition` constructor is `FULL`-only and disappears from that traffic. JWT/OIDC callers get
their mapped profile. Cron-manager jobs now get their declared profile (default `MINIMAL`). The
shell and CLI are unaffected unless they pass a profile.

**What to do.** Either tag the tools your callers need with `MINIMAL` (and `WEBHOOK_SAFE` where safe
for webhook traffic), or keep the old behaviour:

```yaml
jaiclaw:
  security:
    default-tool-profile: FULL   # logs a WARN at startup
```

A single key that needs more than the default can say so, without raising the default for
everyone:

```yaml
jaiclaw:
  security:
    api-keys:
      - name: ops-admin
        secret-ref: op://vault/item/key
        tenant-id: acme
        role: admin
        tool-profile: FULL        # else role-mapping, else default-tool-profile
```

Keys without `tool-profile` use `jaiclaw.security.role-mapping.role-to-profile` for their role, then
the default.

**Role mappings and `jwt.*` now bind.** Before 2.0.0 `jaiclaw.security.role-mapping.*` and
`jaiclaw.security.jwt.*` were silently ignored on the Spring Boot 4 line (a record-binder defect), so
`mode: jwt` could not start and every JWT caller got the default profile. If you have a role mapping
configured, it takes effect now: review it.

## 2. `shell_exec` runs commands without a shell

**What changed.** `shell_exec` no longer runs `sh -c`. The command is parsed into an argument list
(single/double quotes and backslash escapes are honoured) and run directly. Pipes, redirects, `;`,
`&&`, `$VAR`, `$(…)`, backticks, globs, a leading `~`, `NAME=value` prefixes and inline `sh -c` /
`bash -lc` are refused with a tool error that names the property below. In allowlist mode the
parsed program is checked, so `ls; …` no longer runs.

**What to do.** Rewrite such commands as one program with arguments, or opt back in (logs a WARN):

```yaml
jaiclaw:
  tools:
    exec:
      allow-shell-syntax: true
```

Also new: when only some `jaiclaw.tools.exec.*` keys are set, the rest now take their defaults
(`policy: deny-dangerous`, `max-timeout: 300`, the default blocked patterns). Before, `policy` was
null and the timeout 0.

## 3. kubectl is read-only by default

**What changed.** `jaiclaw.tools.exec.kubectl.policy` defaults to `read-only` (was `unrestricted`):
`get`, `describe`, `logs`, `top`, `explain`, `api-resources`, `api-versions`, `version`, and
`config current-context|get-contexts|get-clusters|view` (`--raw` / `--flatten` refused). kubectl runs
from a parsed argument list and shell syntax is refused in every policy.

**What to do.** For write verbs (`apply`, `delete`, `scale`, `rollout`, `exec`, …):

```yaml
jaiclaw:
  tools:
    exec:
      kubectl:
        policy: unrestricted   # or allowlist; logs a WARN
```

## 4. The starter brings security (api-key by default)

**What changed.** `jaiclaw-spring-boot-starter` depends on `jaiclaw-security` (it was optional), so
servlet apps get API-key authentication by default. With no key configured one is generated and
written to `~/.jaiclaw/api-key` (permissions 0600); the startup log shows the masked key and the
header to use. Non-web apps (shell, CLI, batch pipelines) get no filter chain and no Tomcat.

`mode: none` still works when set explicitly, but logs a prominent WARN, still requires a loopback
bind (`server.address: 127.0.0.1`) or `allow-none-on-public-bind: true`, and **fails startup** when
`jaiclaw.security.production=true`.

**What to do.**

- Send `X-API-Key: $(cat ~/.jaiclaw/api-key)` or configure `jaiclaw.security.api-keys[]`, or set a
  mode explicitly.
- Set `jaiclaw.security.production: true` in production so a stray `mode: none` fails the deploy.
- WebFlux-only apps consuming the starter now have Spring Security on the classpath; Boot's default
  reactive security engages unless you provide a `SecurityWebFilterChain`.
- **Apps that serve pages shown inside an iframe** (a device's receiver, a kiosk, an embedded widget) break:
  every response now carries `X-Frame-Options: DENY`, even in `mode: none`, and the browser leaves the frame
  empty. Keep those paths out of Spring Security with a `WebSecurityCustomizer`
  (`web -> web.ignoring().requestMatchers("/display/**")`), not a `SecurityFilterChain`, which would replace
  JaiClaw's chain and its authentication. See
  [OPERATIONS.md § Paths outside JaiClaw's security](user/OPERATIONS.md#paths-outside-jaiclaws-security-pages-others-embed-public-static-content).

## 5. Blank roles no longer admit anonymous callers

**What changed.** `jaiclaw.gateway.admin.roles.admin`, `jaiclaw.compliance.gdpr.roles.operator` and
`jaiclaw.pipeline.authoring.roles.*` default to blank, which documented "any authenticated
principal" but in fact also admitted anonymous callers. Anonymous callers are now always denied.

**Who is affected.** With `jaiclaw.security.mode: none` every caller is anonymous, so `/admin/**`,
`/api/gdpr/**` and `/api/pipeline-studio/**` now return **403**. Use `api-key`, `jwt` or `oidc` to
reach them. A startup WARN lists gated routes that are open (no method security) or closed (mode
none). Authenticated modes are unchanged.

## 6. Pipeline triggers run as the caller's tenant

**What changed (multi-tenant mode only).** `POST /api/pipelines/trigger` takes its tenant from the
authenticated principal. Naming another tenant in `X-Tenant-Id` or the body returns 403 unless the
caller holds the new override role; a trigger with no authenticated tenant returns 403 (it used to
run with a null tenant).

```yaml
jaiclaw:
  pipeline:
    http-trigger:
      tenant-override-role: PIPELINE_OPERATOR   # blank (default) = nobody may override
```

The `pipeline_trigger` agent tool and the `pipeline_trigger` / `pipeline_trigger_sync` MCP tools no
longer offer `tenantId`; a value sent anyway is ignored and the session's or MCP host's tenant is
used (the MCP tools used to reject a mismatch; they now run as the caller). In multi-tenant mode
`pipeline_trigger` returns a tool error when the session has no tenant.

### Execution status and events are tenant-scoped

In multi-tenant mode, `GET /api/pipelines/status/{executionId}`, the render endpoints,
`pipeline_status` / `pipeline_render` (agent tools and MCP) and the SSE streams
(`/api/pipelines/{id}/events`, `/api/pipelines/events`) show only executions of the caller's
tenant. Another tenant's execution, or one with no tenant, answers exactly like a missing id
(404, "not found", or the definition-only render); a caller with no tenant sees none. Single-tenant
mode is unchanged, except that every SSE subscriber now receives every event. Code that constructs
`PipelineRenderService`, `PipelineMcpToolProvider` or `PipelineTriggerController` by hand stays
unrestricted until `setExecutionVisibility(...)` is called; the auto-configuration always calls it.

## 7. Messaging MCP server requires authentication and allow-lists

**What changed.** All 8 messaging MCP tools (`jaiclaw.messaging.enabled=true`) need an authenticated,
non-anonymous caller; under `mode: none` every call returns `Not authenticated`.

| Property (`jaiclaw.messaging.*`) | Default | Meaning |
|---|---|---|
| `send-role` | `ROLE_MESSAGING_SENDER` | send, broadcast, async agent chat |
| `read-role` | `ROLE_MESSAGING_READER` | read other users' sessions |
| `chat-role` | `""` | `agent_chat` (blank = any authenticated caller) |
| `allowed-channels` | `[]` | **empty now means no channel** (single-tenant) |
| `allowed-peers.<channel>` | `{}` | optional recipient allow-list |
| `tenants.<id>.allowed-channels` / `.allowed-peers` | `{}` | multi-tenant; no global fallback |
| `max-recipients-per-broadcast` | `50` | |
| `agent-chat-tool-profile` | `MINIMAL` | cap for agent chat |
| `stdio.principal` / `stdio.tenant-id` / `stdio.roles` | blank / blank / `[]` | identity for `--stdio` |

Broadcasts are all-or-nothing. `agent_chat` sessions are keyed by principal, so sessions keyed by
`peerId` before 2.0.0 are not resumed. Error texts are generic.

## 8. Remote MCP servers: explicit allow-list and exposure

Covered in detail in `docs/user/features/mcp.md`. In short: flat `jaiclaw.mcp-servers.<name>` entries
now connect at startup (they were ignored); remote tools reach the agent only with
`expose-to-agent: true` **and** a non-empty `tools` list (`["*"]` for all); bridged tools default to
the `coding` profile; servers are not reachable through the gateway's `/mcp` routes unless
`expose-via-gateway: true`; in multi-tenant mode list the allowed `tenants`.

## 9. Spring AI and Embabel move together

Spring AI 2.0.4 and Embabel 1.5.6 must be upgraded together: both must resolve the same Anthropic
Java SDK (2.75). If you pin either one yourself, pin both.

## 10. Code-level changes

| Type | Change |
|---|---|
| `JaiClawSecurityProperties.DEFAULT_TOOL_PROFILE_1_2` | removed; use `DEFAULT_TOOL_PROFILE` (`"MINIMAL"`) |
| `ExecPolicyConfig` | canonical constructor gains `allowShellSyntax`; the 4-argument form remains (shell syntax off) |
| `ToolsProperties.ExecToolProperties` | new component `allowShellSyntax` |
| `HttpTriggerProperties` | new fourth component `tenantOverrideRole` |
| `MessagingMcpToolProvider` | constructed with `MessagingMcpToolProvider.builder()` |
| `MessagingMcpProperties` | new components; use `MessagingMcpProperties.defaults()` |
| `McpServerProperties.McpServerEntry` | seven-field constructor replaced by `McpServerEntry.of(...)` |
| `CronJob` | the 11- and 12-argument convenience constructors are removed; use `CronJob.builder()` (the canonical constructor remains) |
| `ChannelsProperties.TelegramProperties` | the 11-argument constructor is private; use the builder or the canonical constructor |

## 11. Webhook signature verification is on by default

**What changed.** Verification now defaults to `true` for Telegram (`verify-webhook`), Slack and
LINE (`verify-signature`) and Discord Interactions (`verify-signature`). An *enabled* channel that
*receives webhooks* fails startup when its secret is missing, naming the property:

| Channel | Webhook mode when | Secret property (gateway env var) |
|---|---|---|
| Telegram | `webhook-url` is set | `jaiclaw.channels.telegram.webhook-secret-token` (`TELEGRAM_WEBHOOK_SECRET_TOKEN`) |
| Slack | Events API (no `app-token`) | `jaiclaw.channels.slack.signing-secret` |
| LINE | always | `jaiclaw.channels.line.channel-secret` |
| Discord | `use-gateway: false` (Interactions) | `jaiclaw.channels.discord.public-key` (`DISCORD_PUBLIC_KEY`) |

Polling Telegram, Socket-Mode Slack and a Gateway-WebSocket Discord bot need no secret. LINE and
Discord now refuse a request whose signature header is missing or empty. Setting a `verify-*`
property to `false` still works and logs a WARN; the `security-hardened` profile no longer needs to
set them. Code that builds `DiscordConfig` or `LineConfig` with the legacy constructors gets
verification on and must supply the key. The gateway app now honours `DISCORD_USE_GATEWAY`.

## 12. Calendar tools take the tenant from the session

The calendar agent tools no longer offer `tenantId` to the model; a value sent anyway is ignored and
the session's tenant (or the configured default) is used.

### Calendar and reminder tools are tagged with profiles

With the default profile now `MINIMAL` and enforced (section 1), the calendar tools — built with the
4-argument `ToolDefinition` constructor, so `FULL`-only — were invisible to most traffic. They are now
tagged by base name (the `calendar_` prefix removed) through `CalendarToolProfiles`:

| Kind | Tools | Visible at |
|---|---|---|
| Read | `list_events`, `get_event`, `get_available_slots`, `list_calendars`, `time_lookup`, `list_reminders`, `get_reminder`, `list_due_reminders`, `list_open_tasks` | `MINIMAL`, `WEBHOOK_SAFE`, `MESSAGING`, `CODING` (and `FULL`) |
| Write | `create_event`, `update_event`, `delete_event`, `create_calendar`, `create_reminder`, `update_reminder`, `delete_reminder`, `complete_task`, `snooze_reminder`, `ack_reminder` | `MESSAGING`, `CODING` (and `FULL`) |
| Any other name | — | `FULL` only |

**Who is affected.** Callers at `MINIMAL` / `WEBHOOK_SAFE` now see the read tools; write tools need
`MESSAGING` or above. A custom subclass of `AbstractCalendarTool` is tagged the same way by its name;
one that passes explicit profiles keeps them. Code bridging calendar tools from elsewhere (e.g. an MCP
calendar server) can call `CalendarToolProfiles.withProfiles(definition)` or
`CalendarToolProfiles.forTool("list_reminders")`.

## 14. Verified webhook senders can get a higher tool profile (opt-in)

Nothing changes unless you configure it. Every `/webhook/{channelId}` message still runs at
`WEBHOOK_SAFE`. New: `jaiclaw.gateway.webhook.verified-sender-tool-profiles.<channelId>` gives a higher
profile (normally `MESSAGING`) to a message that passed the channel's signature verification **and**
came from a sender on its non-empty allow-list — so an allow-listed Telegram user can reply
`done 42` and have the agent complete the reminder. `CODING` / `FULL` additionally need
`jaiclaw.gateway.webhook.allow-privileged-verified-sender-profiles: true`. Startup fails when the
channel is not registered, has verification off, or has no allow-list. Telegram is supported today;
see [TELEGRAM-SETUP.md](user/TELEGRAM-SETUP.md#let-allow-listed-users-act-on-their-replies-webhook-mode-150).
A channel adapter supports it by implementing `io.jaiclaw.gateway.webhook.sender.WebhookSenderVerifier`.

## 13. Cron job tool profiles are capped

**What changed.** A cron-manager job no longer runs with whatever `toolProfile` its creator asked
for. The effective profile is the least privileged of:

1. the requested `toolProfile` (default `MINIMAL`),
2. the caller's own tool profile, when the request is authenticated (API key, JWT or OIDC), and
3. the ceiling `jaiclaw.cron.manager.max-tool-profile`, default **`MESSAGING`**.

A request above the cap is lowered, not refused. `create_job` then starts its result with a line
such as `Created job <id> with tool profile MESSAGING (requested FULL; capped by the operator
ceiling jaiclaw.cron.manager.max-tool-profile=MESSAGING)`, stores the lowered profile and logs it
at INFO. Callers with no known profile (shell commands, `mode: none`, code calling
`CronJobManagerService.createJob`) are capped by the ceiling only. An unknown `toolProfile` value
is a tool error naming the valid values instead of an exception.

**Who is affected.** Anyone with `CODING` or `FULL` cron jobs. Jobs already stored in H2 above the
ceiling keep their stored value but *run* at the ceiling; each one logs a WARN the first time it
runs.

**Keep the old behaviour.** Raise the ceiling explicitly on the cron-manager app:

```yaml
jaiclaw:
  cron:
    manager:
      max-tool-profile: CODING   # or FULL — never the default
```

Even then a job created over MCP never exceeds the profile of the key that created it, so give the
key that creates `FULL` jobs a `FULL` tool profile (`jaiclaw.security.api-keys[].tool-profile`).
When the gateway bridges cron-manager tools to its agent, that is the gateway's key — keep it below
`FULL` so chat users cannot schedule `FULL` jobs.
