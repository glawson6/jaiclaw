# Reminders

*Since 2.0.0.* Modules: `jaiclaw-reminders`, `jaiclaw-calendar-api`; starter `jaiclaw-starter-reminders`.

`jaiclaw-reminders` delivers due reminders to your channels, such as Telegram, e-mail or a
macOS notification. It can escalate reminders nobody acknowledged. It can also run three
optional scheduled agent jobs: a morning agenda, an overdue follow-up and a weekly review.

The module is only a **client**. Reminders are stored behind the `ReminderProvider` SPI from
[`jaiclaw-calendar-api`](CALENDAR-API.md). Supply one provider bean:

| Where reminders live | Provider bean |
|---|---|
| In the same app | add `jaiclaw-calendar` with `jaiclaw.calendar.enabled: true`. It provides an in-memory provider, or a Redis one with `jaiclaw.calendar.provider: redis` |
| In a calendar server | your own `ReminderProvider`, e.g. a REST client of that server |

## Add it

```xml
<dependency>
    <groupId>io.jaiclaw</groupId>
    <artifactId>jaiclaw-starter-reminders</artifactId>
</dependency>
```

The starter brings `jaiclaw-reminders`, `jaiclaw-calendar-api`, `jaiclaw-cron`,
`jaiclaw-channel-macos` and `jaiclaw-mcp-client`. The macOS channel stays off until you
enable it, and only activates on macOS. The MCP client lets the agent jobs use a remote
calendar server's tools. Add the channel modules you deliver to, such as
`jaiclaw-channel-telegram`.

## How delivery works

The dispatcher is a plain cron task, with no LLM involved. By default it runs every minute.
On each run it:

1. Lists the reminders due now, including ones up to `lookback` (default 60 minutes) in the past.
2. **Claims** each one before sending it (`markSent`). If another instance already claimed it,
   the reminder is skipped. Delivery is therefore *at most once* across replicas: a crash
   between claim and send loses that message instead of sending it twice.
3. Sends it to the reminder's channels. If the reminder names none, it goes to
   `default-channels`, addressed to `targets.<channel>`.

**When every channel fails:**
- **One-off reminder:** it is re-armed and retried, up to `max-delivery-attempts` (default 3).
  After that it is left `SENT`, with `delivery.failed=true` in its metadata.
- **Recurring reminder:** it has already moved to its next occurrence, so the missed
  occurrence is logged at ERROR but not replayed.

**Escalation** (off by default) re-sends a reminder that was delivered but not acknowledged
within `escalation.after`. It goes to the first of `escalation.channels` that accepts it.

## Configuration

```yaml
jaiclaw:
  calendar:
    enabled: true            # in-process provider from jaiclaw-calendar
  reminders:
    tenant-id: default       # tenant whose reminders are dispatched
    zone: Europe/Berlin      # times in messages and the agent jobs (default: system zone)
    default-channels: [telegram]
    targets:
      telegram: "123456789"  # chat id; e-mail takes an address; macos needs none
    lookback: 60m
    batch-limit: 50
    max-delivery-attempts: 3
    escalation:
      enabled: true
      after: 15m
      channels: [macos, telegram]
      max-age: 24h           # never escalate reminders older than this
    jobs:
      agent-id: default
      agenda:        { enabled: true }                    # 0 7 * * MON-FRI
      follow-up:     { enabled: true }                    # 0 17 * * *
      weekly-review: { enabled: true, schedule: "0 18 * * SUN" }
```

Every property and its default is documented in `ReminderProperties`.
`jaiclaw.reminders.enabled: false` turns the whole module off.

## The agent jobs

Each job is a stored cron job that runs a read-only prompt (`ReminderPrompts`) and sends the
answer to `delivery-channel` / `delivery-target`. These default to the first default channel
and its target. If there is nothing to report, the job answers `NO_UPDATE` and nothing is sent.

- **Tool profile:** the jobs run at the cron tool profile, `jaiclaw.cron.tool-profile`
  (default `MINIMAL`). That profile includes the calendar read tools (`list_events`,
  `list_due_reminders`, `list_open_tasks`, and so on) but no write tools. See
  [Tool profiles](API-KEY-AUTHENTICATION.md#6-tool-profiles).
- **Remote calendar tools:** if they come from an MCP server registered with a prefix, set
  `tool-prefix` (for example `calendar_`). The prompts write tool names as `{tool:name}`, and
  this prefix is applied to them.
- **Bundled skill:** the module ships the `calendar-assistant` skill. It covers conversation
  conventions such as "remind me to X at T", "done" and "snooze 30m". It is only in the
  prompt when you allow it (`jaiclaw.skills.allow-bundled: [calendar-assistant]`).

## Multi-tenancy

The dispatcher handles one tenant, `tenant-id`. Provider keys are tenant-scoped; the Redis
provider uses `<tenantId>:<reminderId>`. For several tenants, run one dispatcher per tenant,
or supply a provider that spans tenants.

## Troubleshooting

At startup, a WARN says what is missing when reminders are enabled but cannot be dispatched:
no `ReminderProvider`, no `ChannelRegistry`, or no `CronService`. The most recent delivery
failures are kept in memory (`ReminderDispatcher.recentFailures()`) and logged at ERROR.
