# Configuration Reference

> **Audience:** anyone running JaiClaw beyond the quickstart. For the
> first 10 minutes, see [GETTING-STARTED.md](GETTING-STARTED.md). For
> deep operational topics (deployment, k8s, profiles), see
> [OPERATIONS.md](OPERATIONS.md).

This page covers what to put in `application.yml` (or
`SPRING_APPLICATION_JSON`, or env vars) for the most common
deployment shapes.

## Minimal viable config

Everything below is optional except these five lines:

```yaml
jaiclaw:
  skills:
    allow-bundled: []           # don't ship ~26K tokens of skills per call
  identity:
    name: My Agent
spring:
  ai:
    model:
      chat: anthropic
    anthropic:
      api-key: ${ANTHROPIC_API_KEY:not-set}
```

That's a working JaiClaw — gateway boots, `/api/chat` accepts
requests, the agent calls Anthropic with no extra context.

## Provider configuration

JaiClaw delegates LLM calls to Spring AI. Each provider has a
namespace under `spring.ai.<provider>` and is selected via
`spring.ai.model.chat`. The provider's starter must be on the
classpath.

### Anthropic (most common)

```yaml
spring:
  ai:
    model:
      chat: anthropic
    anthropic:
      api-key: ${ANTHROPIC_API_KEY:not-set}
      base-url: ${ANTHROPIC_BASE_URL:https://api.anthropic.com}
      chat:
        options:
          model: ${ANTHROPIC_MODEL:claude-sonnet-4-5}
          max-tokens: 4096
```

**Gotcha:** Spring AI 1.1.x (pre-1.0.0 line) defaulted to the retired
`claude-3-7-sonnet-latest` if `chat.options.model` is unset. Always
specify the model explicitly.

### OpenAI

```yaml
spring:
  ai:
    model:
      chat: openai
    openai:
      api-key: ${OPENAI_API_KEY:not-set}
      chat:
        options:
          model: ${OPENAI_MODEL:gpt-4o-mini}
```

### Google Gemini

```yaml
spring:
  ai:
    model:
      chat: vertex-ai-gemini
    vertex:
      ai:
        gemini:
          project-id: ${GCP_PROJECT_ID}
          location: us-central1
          chat:
            options:
              model: gemini-2.0-flash
```

### Ollama (local)

```yaml
spring:
  ai:
    model:
      chat: ollama
    ollama:
      base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
      chat:
        options:
          model: ${OLLAMA_MODEL:gemma3:12b}
```

See [OLLAMA-TUNING-GUIDE.md](OLLAMA-TUNING-GUIDE.md) for parameter
tuning, and [GEMMA4-HARDWARE-GUIDE.md](GEMMA4-HARDWARE-GUIDE.md) for
VRAM budgets and model selection.

### MiniMax (via the Anthropic-compatible endpoint)

The cleanest way to use MiniMax is **as an Anthropic provider** with
a redirected base URL — don't add the MiniMax starter at the same
time as the Anthropic starter (they create competing model beans;
see CLAUDE.md for the three-layer architecture details):

```yaml
embabel:
  models:
    default-llm: claude-sonnet-4-5      # the Anthropic registered name

spring:
  ai:
    anthropic:
      api-key: ${MINIMAX_API_KEY}
      base-url: https://api.minimax.io/anthropic
      chat:
        options:
          model: M2-her                  # MiniMax model id sent in the request
```

### Other providers

Available via dedicated Spring Boot starters and the matching
`jaiclaw-starter-<provider>` BOM entry: AWS Bedrock, Azure OpenAI,
DeepSeek, Mistral, OCI GenAI. Add the `jaiclaw-starter-<provider>`
dependency and set `spring.ai.model.chat` to the provider key.

## Channel configuration recipes

The channel adapter you don't depend on adds nothing at runtime — the
starter is the on/off switch.

### Recipe 1 — Anthropic + Telegram (single-channel chat bot)

```xml
<dependency>
  <groupId>io.jaiclaw</groupId>
  <artifactId>jaiclaw-spring-boot-starter</artifactId>
</dependency>
<dependency>
  <groupId>io.jaiclaw</groupId>
  <artifactId>jaiclaw-channel-telegram</artifactId>
</dependency>
<dependency>
  <groupId>org.springframework.ai</groupId>
  <artifactId>spring-ai-starter-model-anthropic</artifactId>
</dependency>
```

```yaml
jaiclaw:
  skills:
    allow-bundled: []
  channels:
    telegram:
      enabled: true
      bot-token: ${TELEGRAM_BOT_TOKEN}
      mode: ${TELEGRAM_MODE:polling}     # 'polling' for dev, 'webhook' for prod

spring:
  ai:
    model:
      chat: anthropic
    anthropic:
      api-key: ${ANTHROPIC_API_KEY}
```

Full walkthrough — including how to set up the bot itself — is in
[TELEGRAM-SETUP.md](TELEGRAM-SETUP.md).

### Recipe 2 — OpenAI + Slack

```yaml
jaiclaw:
  channels:
    slack:
      enabled: true
      bot-token: ${SLACK_BOT_TOKEN}
      app-token: ${SLACK_APP_TOKEN}        # for socket-mode
      socket-mode: true
      verify-signature: true              # HMAC check — default true since 2.0.0

spring:
  ai:
    model:
      chat: openai
    openai:
      api-key: ${OPENAI_API_KEY}
```

### Recipe 3 — Ollama-only (local, no cloud)

```yaml
jaiclaw:
  skills:
    allow-bundled: []
  identity:
    name: Local Agent

spring:
  ai:
    model:
      chat: ollama
    ollama:
      base-url: http://localhost:11434
      chat:
        options:
          model: gemma3:12b
```

No channel adapter — drives the agent purely through `/api/chat`.
Useful for testing and CI.

### Recipe 4 — Multi-channel gateway

The gateway can listen on every adapter at once. Same wiring as the
single-channel recipes; just add more `jaiclaw.channels.X.enabled:
true` entries.

```yaml
jaiclaw:
  channels:
    telegram:
      enabled: true
      bot-token: ${TELEGRAM_BOT_TOKEN}
    slack:
      enabled: true
      bot-token: ${SLACK_BOT_TOKEN}
    discord:
      enabled: true
      bot-token: ${DISCORD_BOT_TOKEN}
      use-gateway: true
```

## Persistence

Three sessions storage modes, set via `jaiclaw.sessions.mode`:

| Mode | When to use |
|---|---|
| `memory` (default) | Single-process dev. Sessions die on restart. |
| `json-file` | Single-process dev/prod with restart-survivability. Path: `jaiclaw.sessions.json-file.path` |
| `redis` | Multi-replica prod. Requires `spring.data.redis.host`. |

The same modes are available for the artifact store, audit log, and
docstore — each independently configurable.

## Multi-tenancy mode

```yaml
jaiclaw:
  tenant:
    mode: single       # or 'multi'
    default-tenant-id: ${JAICLAW_TENANT_ID:default}    # override in production!
    strict-default-tenant-id: false  # set true to fail-fast on weak default
```

In `multi` mode the gateway resolves tenant from the JWT (configure
`jaiclaw.security.jwt.tenant-claim`); all storage is tenant-scoped.

**Production gotcha:** `default-tenant-id` defaults to the literal
string `"default"` for SINGLE mode. This is **predictable** — an
attacker who can supply tenant-id headers may probe under the
`"default:"` namespace. Override it to a high-entropy value in
production (UUID or random hex). Enable
`strict-default-tenant-id: true` to fail-fast on weak values at
startup.

## Skills

Whole topic. See [SKILLS.md](SKILLS.md) for the cost story
(default loads ~26K tokens per call) and the `allow-bundled` /
`workspace-dir` config.

## Security modes

```yaml
jaiclaw:
  security:
    mode: none           # or 'api-key' or 'jwt'
    api-key: ${JAICLAW_API_KEY:}    # for mode=api-key
    api-key-file: ${HOME}/.jaiclaw/api-key   # alternative
    jwt:
      secret: ${JAICLAW_JWT_SECRET}             # >= 32 chars for HS256
      issuer: jaiclaw
      tenant-claim: tenant_id
      role-claim: roles
    timing-safe-api-key: true                 # constant-time compare
    rate-limit:
      enabled: false                            # off by default
```

All three modes emit the same response headers (HSTS,
X-Frame-Options, Referrer-Policy, X-Content-Type-Options). `X-Frame-Options: DENY`
stops any page of the app being shown in another page's iframe; to serve pages that
others embed, keep those paths out of Spring Security with a `WebSecurityCustomizer`
(never your own `SecurityFilterChain`, which replaces JaiClaw's) — see
[OPERATIONS.md § Paths outside JaiClaw's security](OPERATIONS.md#paths-outside-jaiclaws-security-pages-others-embed-public-static-content).

Optional `security-hardened` Spring profile flips on all hardening
flags at once. Use `SPRING_PROFILES_ACTIVE=security-hardened` in
production.

Full reference — including the rate-limit knobs and the six
individual hardening flags — in [OPERATIONS.md § Security](OPERATIONS.md#security).

### Webhook sender tool profiles — `jaiclaw.gateway.webhook`

Every `POST /webhook/{channelId}` message runs at `WEBHOOK_SAFE`. A channel can raise that for
messages that passed its signature verification **and** came from a sender on its non-empty
allow-list (opt-in, 2.0.0; Telegram only today):

```yaml
jaiclaw:
  gateway:
    webhook:
      verified-sender-tool-profiles:
        telegram: MESSAGING                        # unset = WEBHOOK_SAFE for everyone
      allow-privileged-verified-sender-profiles: false   # true is required for CODING / FULL
```

Startup fails for a channel that is not registered, has verification off, or has no allow-list.
Details in [TELEGRAM-SETUP.md](TELEGRAM-SETUP.md#let-allow-listed-users-act-on-their-replies-webhook-mode-150).

## Gateway WebSocket

The gateway registers a WebSocket handler at `/ws/session/{sessionKey}`
when `spring-boot-starter-websocket` is on the classpath. Two knobs are
exposed on `jaiclaw.gateway.websocket.*`:

```yaml
jaiclaw:
  gateway:
    websocket:
      path: /ws/session/**                         # default — Spring path pattern
      allowed-origin-patterns: "*"                 # default; CSV in YAML
```

For production, replace the `*` default with explicit origin patterns:

```yaml
jaiclaw:
  gateway:
    websocket:
      allowed-origin-patterns: "https://app.example.com,https://admin.example.com"
```

Both properties are added in 0.8.0. The fix that prompted them is in
[release-0.8.0.md](../../releases/release-0.8.0.md) (the
documented handler was previously declared as a bean but not bound to
any URL — silently 404'd).

## 1.2.0 features (all opt-in)

Every group below is **off by default**; an existing deployment behaves exactly
as it did before 1.2.0 until one is enabled.

### Runtime guards — `jaiclaw.agent.agents.<name>.tool-loop`

```yaml
jaiclaw:
  agent:
    agents:
      default:
        tool-loop:
          mode: explicit            # guards apply to the explicit loop
          max-iterations: 25        # hard cap (pre-existing)
          budget-max-iterations: 0  # 0 = use max-iterations
          budget-warning-ratio: 0.9 # tell the model to wrap up at 90%
          repetition-threshold: 3   # identical consecutive calls (0 = off)
          approval-floors:
            shell_exec: PROMPT_ALWAYS   # NONE | PROMPT_ALWAYS | DENY
            file_write: PROMPT_ALWAYS
```

Guards are neutral at these defaults except the iteration cap that already
existed. See [`BUDGETS-AND-GUARDS.md`](./BUDGETS-AND-GUARDS.md).

### Emergency stop

```yaml
jaiclaw:
  gateway:
    estop-message: "Assistant is paused by the operator."
```

The stop itself is a file at `$JAICLAW_HOME/ESTOP`, not a property —
`jaiclaw pause` / `jaiclaw resume`. See [`EMERGENCY-STOP.md`](./EMERGENCY-STOP.md).

### Subagent delegation — `jaiclaw.agent.delegation`

```yaml
jaiclaw:
  agent:
    delegation:
      enabled: false            # default: tools are not registered at all
      max-depth: 2
      max-concurrent: 4         # per parent session; overflow QUEUES
      child-max-iterations: 50
      default-child-profile: MINIMAL
      wait-timeout: 10m
      kanban-enabled: false
```

See [`DELEGATION.md`](./DELEGATION.md).

### Tool search — `jaiclaw.tools.search`

```yaml
jaiclaw:
  tools:
    search:
      enabled: false            # default: nothing deferred, no tool_search
      sources: [mcp, camel]     # defer whole classes of tools
      sections: [k8s]
      globs: ["kubectl_*"]
      names: [some_rare_tool]
      limit: 5
```

Deferral is context economy, **not** access control — profiles and allow/deny
remain the security boundary. See [`TOOL-SEARCH.md`](./TOOL-SEARCH.md).

### Learning loop — `jaiclaw.learning`

```yaml
jaiclaw:
  learning:
    mode: off                 # off | propose | auto
    selectivity: balanced     # conservative | balanced | eager
    review-min-turns: 0       # 0 = use the selectivity default
    review-min-interval:      # unset = use the selectivity default
    max-transcript-chars: 12000
    proposals-dir: ${user.home}/.jaiclaw/learning
    skills-dir: ${user.home}/.jaiclaw/skills/learned
    auto-allow-patches: false
    curator-enabled: true
    curator-stale-after: 30d
    curator-archive-after: 90d
```

`mode: off` creates zero beans. See [`LEARNING.md`](./LEARNING.md).

### OpenAI-compatible API — `jaiclaw.gateway`

```yaml
jaiclaw:
  gateway:
    openai-api-enabled: false
    openai-api-session-strategy: per-request   # or by-user-header
```

**Performs no authentication of its own** — front `/v1/**` before enabling.
See [`OPENAI-COMPATIBLE-API.md`](./OPENAI-COMPATIBLE-API.md).

### Webhook channel — `jaiclaw.channels.webhook`

```yaml
jaiclaw:
  channels:
    webhook:
      enabled: false
      routes:
        - route-id: github-pr
          secret: ${GITHUB_WEBHOOK_SECRET}   # required — no secret, no route
          tenant-id: acme
          agent-id: reviewer
          session-mode: ISOLATED             # or PER_ROUTE
```

Sessions are clamped to the `WEBHOOK_SAFE` tool profile regardless of
configuration. See [`WEBHOOK-CHANNEL.md`](./WEBHOOK-CHANNEL.md).

## Error replies — `jaiclaw.agent.agents.<name>.error-messages`

When a run fails, the user gets one plain sentence, never the exception or the provider's error
body. The sentence depends on the failure: `provider-error` when the model provider failed
(authentication, quota, rate limit, outage, transport), `general-error` for anything else. Both
are configurable per agent, and per tenant through the tenant's `error-messages`, which wins:

```yaml
jaiclaw:
  agent:
    agents:
      default:
        error-messages:
          provider-error: "The assistant is unavailable right now. Please try again later."
          general-error: "Something went wrong. Please try again."
```

The reply carries `metadata.error` (`"provider"` / `"general"`); `/api/chat` returns it as the
`error` field and WebSocket `response` frames as `"error"`. The full error, with its stack trace,
is logged at ERROR.

## Retention (1.2.0 follow-up)

Two stores grew without bound before 1.2.0. Both fixes default to **disabled**,
reproducing the old behaviour — silently dropping sessions or deleting audit data
on upgrade would be worse than the leaks.

### Live sessions

`InMemorySessionManager` held every session for the life of the process. Bound it
programmatically:

```java
InMemorySessionManager sessions = new InMemorySessionManager(tenantGuard, hooks);
sessions.setRetentionPolicy(SessionRetentionPolicy.bounded());   // 10k / 24h / 500 msgs
// or tune each dimension:
sessions.setRetentionPolicy(new SessionRetentionPolicy(
        5_000,                    // max live sessions (0 = unlimited)
        Duration.ofHours(12),     // idle timeout   (null = no idle eviction)
        200));                    // max messages per session (0 = unlimited)
```

Eviction is **idle-first, then size** — the longest-untouched session goes first,
because a conversation nobody has touched in a day is likelier finished than one
that started a day ago and is still running. The session being created is never
evicted. Each eviction fires `SessionEndedEvent`.

`RedisSessionManager` already has a TTL (30 days by default) and is unaffected.

### Archived transcripts

`FileTranscriptStore` wrote to disk forever — a data-protection problem, not a
disk-space one. `TranscriptRetentionSweeper` deletes whole day-partitions past a
window:

```java
var sweeper = new TranscriptRetentionSweeper(storeDir, Duration.ofDays(90));
sweeper.start();    // no-op unless a retention window is configured
```

It works at the partition level, so it never parses a transcript, never decides
from file contents, and cannot delete today's data through a rounding error.
Directories whose names are not ISO dates are left untouched. The first sweep is
deferred one interval, so startup does no deletion work.

> If you later enable batch skill extraction, note that retention and extraction
> pull in opposite directions — extraction only ever sees what retention kept.
> See [`DESIGN-1.3.0-SKILL-EXTRACTION.md`](../issues/DESIGN-1.3.0-SKILL-EXTRACTION.md) §2.

## Environment-variable cheat sheet

Spring Boot binds every `jaiclaw.*` property to a `JAICLAW_*` env
var (uppercase, `.` → `_`, `-` → `_`). The shortest practical setup:

| Env var | Purpose |
|---|---|
| `ANTHROPIC_API_KEY` | Anthropic provider |
| `OPENAI_API_KEY` | OpenAI provider |
| `JAICLAW_API_KEY` | API-key auth mode |
| `JAICLAW_TENANT_DEFAULT_TENANT_ID` | Override SINGLE-mode tenant id |
| `GATEWAY_PORT` | Override default 8080 |
| `TELEGRAM_BOT_TOKEN` | Telegram channel |
| `SLACK_BOT_TOKEN`, `SLACK_APP_TOKEN` | Slack channel |
| `DISCORD_BOT_TOKEN` | Discord channel |
| `OLLAMA_BASE_URL` | Local Ollama endpoint |

Full env-var reference: [OPERATIONS.md § Environment Variables](OPERATIONS.md#environment-variables).
