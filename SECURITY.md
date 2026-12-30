# Security Policy

## Supported Versions

Security fixes ship on the latest minor release. The previous minor is
best-effort; older lines require an upgrade.

| Version | Supported             |
| ------- | --------------------- |
| 2.0.x   | :white_check_mark:    |
| 1.4.x   | :warning: best-effort |
| < 1.4   | :x: upgrade required  |

**2.0.0 closes eight HIGH findings that are present in every 1.x release**, including two
controls that never worked: the request tool profile was not enforced, and
`jaiclaw.security.jwt.*` / `role-mapping.*` were not bound on Spring Boot 4. Treat the
upgrade from 1.x as security-relevant ([migration guide](docs/MIGRATION-2.0.md)). 2.0.0 is on
TapTech Nexus; Maven Central is pending.

**1.2.0 fixed two critical defects present in every earlier release.** If you
are on 1.1.x or below, treat the upgrade as security-relevant rather than
routine:

- Tenant context could be established from an **unverified** JWT. In the
  default `api-key` mode no JWT-validating filter existed, so an attacker
  needed only to *omit* a valid signature to name another tenant.
- Tool authorization failed **open** — agents ran with the full tool surface
  (shell, filesystem, browser) on every request in api-key mode, on every
  channel-originated message, and on the `permitAll` `/webhook/**` path.

See [`releases/release-1.2.0.md`](releases/release-1.2.0.md) for the breaking
changes the upgrade carries.

## Reporting a Vulnerability

**Please do not open public GitHub issues for security vulnerabilities.**

Email **gregory.lawson@taptech.net** with:

1. A description of the issue and the affected modules / version(s).
2. Steps to reproduce, ideally with a minimal failing example.
3. The impact you observed (information disclosure, RCE, privilege
   escalation, denial-of-service, etc.).
4. Any suggested remediation, if you have one.

You should receive an acknowledgement within **3 business days**. If you
don't, please follow up — the email may have been caught by spam
filtering.

## Disclosure Timeline

We aim to:

- Acknowledge the report within 3 business days.
- Provide an initial assessment (severity, scope, planned fix) within
  10 business days.
- Release a patch within 30 days for high-severity issues, and within
  90 days for medium-severity issues.
- Credit the reporter in the release notes (unless they prefer to
  remain anonymous).

For critical issues (active exploitation, RCE in default
configuration), we will aim for a same-week patch and coordinate
disclosure.

## Scope

In-scope:

- Any module under `core/`, `channels/`, `extensions/`, `apps/`,
  `tools/`, `jaiclaw-starters/`, `jaiclaw-spring-boot-starter/`, or
  `jaiclaw-bom/`.
- The Maven Central artifacts published from this repository.
- Default-on behavior of `start.sh`, `quickstart.sh`, and the supplied
  Docker images.

Out of scope:

- Vulnerabilities in third-party LLM provider APIs themselves
  (Anthropic, OpenAI, etc.) — report those to the upstream vendor.
- Issues that require an attacker to already have administrative
  control of the JaiClaw process or the host it runs on.
- Issues in example apps under `jaiclaw-examples/` unless they
  demonstrate a flaw in JaiClaw itself (examples are documentation,
  not production-shaped).
- Dependency CVEs already triaged as false-positives, tracked in
  [`.security/dependency-check-suppressions.xml`](.security/dependency-check-suppressions.xml).

## Hardening Recommendations

Several security knobs are **opt-in** by design:

- `SPRING_PROFILES_ACTIVE=security-hardened` enables HMAC webhook
  verification, SSRF guards, timing-safe API-key comparison, and other
  hardening — see `docs/user/OPERATIONS.md`.
- `jaiclaw.compliance.profile=soc2` is the **hardened commercial posture**:
  tamper-evident audit chain, encryption at rest, `MINIMAL` default tool
  profile, HTTPS guard, rate limiting. See
  [`docs/compliance/soc2.md`](docs/compliance/soc2.md) for the Trust Services
  Criteria mapping — and for why a framework cannot itself be SOC 2 compliant.
- `jaiclaw.compliance.profile={gdpr|hipaa|both}` layers GDPR + HIPAA
  orchestration on top of `security-hardened`: retention enforcement,
  LLM-call auditing, BAA-eligible provider warnings, and an HTTPS
  startup guard. Individual flags at `jaiclaw.compliance.*` override
  any element of the profile bundle. See
  [docs/user/COMPLIANCE.md](docs/user/COMPLIANCE.md) for the full
  article-to-capability mapping.
- `jaiclaw.tenant.strict-default-tenant-id=true` rejects weak
  `default-tenant-id` values at startup; required for production
  multi-tenant deployments.
- `jaiclaw.security.rate-limit.enabled=true` enables the built-in
  rate limiter (off by default — typically lives upstream at the CDN /
  gateway).
- HTTPS termination, secret storage, and inbound network policy are
  the operator's responsibility.

### Authentication (1.2.0)

- **`jaiclaw.security.default-tool-profile`** — the profile applied when no
  authenticated tool profile is present (api-key callers whose key has neither
  a `tool-profile` nor a mapped role, `mode=none`, channel-originated messages,
  pipeline and Camel agent stages). **Defaults to `MINIMAL` since 2.0.0** (it was the fail-open `FULL`
  from 1.2.0 through 1.4.x). Since 2.0.0 the request profile also actually
  bounds the tools the agent is offered: the effective set is the agent's
  configured tools intersected with the request profile. Set it to `FULL`
  explicitly only for a deployment that needs it; a WARN at startup says so.
- **`jaiclaw.security.api-keys[]`** — replaces the single shared key. Each key
  binds to exactly one tenant and one role, so revoking a capability is
  deleting one key and a leaked key exposes one (tenant, role) pair. The
  legacy `jaiclaw.security.api-key` scalar still works in single-tenant mode.
  Since 2.0.0 a key may also carry its own `tool-profile` (else its `role` is
  mapped through `jaiclaw.security.role-mapping.role-to-profile`, else the
  default applies), so one admin key can be `FULL` while the default stays
  `MINIMAL`; each key wider than the default is logged at INFO at startup.
- **`jaiclaw.security.mode=oidc`** — validates tokens against an identity
  provider's JWKS (`jaiclaw-security-oidc`, opt-in dependency). Preferred over
  `mode=jwt`, whose shared HMAC secret means every verifier can also mint
  tokens. Provider-agnostic.
- **`jaiclaw.identity.link.enabled=true`** — proves a channel user controls an
  external identity, so tenancy and authorization derive from the person
  rather than the bot. Without it, channel identity is asserted and never
  verified.

See [`docs/user/API-KEY-AUTHENTICATION.md`](docs/user/API-KEY-AUTHENTICATION.md),
[`docs/user/OIDC-AUTHENTICATION.md`](docs/user/OIDC-AUTHENTICATION.md) and
[`docs/user/VERIFIED-IDENTITY.md`](docs/user/VERIFIED-IDENTITY.md).

### Known weak defaults

Stated plainly so operators can decide rather than discover:

- ~~**`default-tool-profile` is `FULL`**~~ — **fixed in 2.0.0**: the default is
  `MINIMAL`. The flip was promised for 1.3.0, built for 1.4.0 and held back so
  1.4.0 stayed additive. Before 1.3.0 retagged the read-only tools,
  `ToolDefinition`'s convenience constructors defaulted every tool to
  `Set.of(FULL)`, so `MINIMAL` would have removed 7 of the 8 default built-ins.
  `MINIMAL` grants a usable working set (`file_read`, `web_search`, `web_fetch`,
  `tool_search`, ASCII rendering, `glob`/`grep`, read-only task and wiki tools)
  and `WEBHOOK_SAFE` grants what its documentation always claimed. Custom tools
  built with the 4-argument `ToolDefinition` constructor are `FULL`-only, so an
  app whose gateway traffic needs them must tag them with the profiles they
  belong to, give the API keys that need them `tool-profile: FULL` (2.0.0+), or
  set `default-tool-profile: FULL` (the shipped examples that need their tools
  do the last).
- ~~**`shell_exec` runs `sh -c`**~~ — **fixed in 2.0.0**: the command is split
  into an argument list and executed directly; pipes, redirects, chaining,
  substitution, expansion, globbing and `sh -c '...'` are refused with a tool
  error. `jaiclaw.tools.exec.allow-shell-syntax=true` restores `sh -c` (the
  exec policy still applies, and a startup WARN names the setting).
- ~~**`kubectl_exec` is `unrestricted`**~~ — **fixed in 2.0.0**:
  `jaiclaw.tools.exec.kubectl.policy` defaults to `read-only` (`get`,
  `describe`, `logs`, `top`, `explain`, `api-resources`, `api-versions`,
  `version`, `config current-context|get-contexts|get-clusters|view` without
  `--raw`/`--flatten`), kubectl is executed without a shell, and shell syntax is
  refused in every policy. `unrestricted` is an explicit opt-in with a startup WARN.
- ~~**The starter ships without authentication**~~ — **fixed in 2.0.0**:
  `jaiclaw-spring-boot-starter` depends on `jaiclaw-security`, so every servlet
  app built on it runs in `api-key` mode unless configured otherwise (a key is
  generated into `~/.jaiclaw/api-key` when none is configured). `mode: none`
  still works when set explicitly, logs a WARN banner, is refused on a
  non-loopback bind without `allow-none-on-public-bind`, and is refused outright
  when `jaiclaw.security.production=true`.
- **Actuator endpoints perform no authorization of their own**, with one
  exception. `/actuator/jaiclaw-estop` is state-mutating and can pause every
  agent in the deployment, so as of 1.3.0 it is **off by default**
  (`jaiclaw.gateway.admin.estop.endpoint-enabled`) and its write operation is
  role-guarded (`jaiclaw.gateway.admin.estop.role`). A blank role **denies**
  here — deliberately unlike the admin/GDPR controllers below — and enabling the
  endpoint under `jaiclaw.security.mode=none` without a role refuses to start,
  because that mode's filter chain is `permitAll`. `bin/jaiclaw pause` remains
  the always-available path and needs no HTTP surface at all.
  The other endpoints (`jaiclaw-api-keys`, `pipelines`, `kanban`,
  `agentmind-tendencies`) are read-only but still disclose configuration; front
  `/actuator/**` with the same auth as the rest of your admin surface.
- **`/webhook/**` is `permitAll`** by design, since platforms cannot present a
  key. Sessions it creates are clamped to `WEBHOOK_SAFE`, and per-platform
  signature verification is **opt-in** via the `security-hardened` profile —
  enable it.
  - **Discord gained Ed25519 interaction verification in 1.3.0**
    (`jaiclaw.channels.discord.verify-signature` + `public-key`). Before that it
    verified *nothing* while still answering Discord's PING challenge, so the
    endpoint passed setup checks while accepting forged interactions. Webhook-mode
    deployments should set both; the adapter refuses to start if verification is
    on without a key, and warns loudly when it is off.
  - **Slack and Telegram reject on a blank secret as of 1.3.0.** Before that,
    verification was skipped entirely when the secret was unset *even with the
    verify flag on* — the likely state for anyone who activated
    `security-hardened` and stopped there. Now the verify flag without its secret
    returns 401 on every webhook, which is the point: they were never verified.
  - **Discord signatures carry a five-minute replay window (1.3.0).** The
    signed timestamp is checked against the adapter clock, matching the Slack
    verifier; a captured, correctly signed interaction can no longer be
    replayed indefinitely.
  - **SMS (Twilio) cannot verify signatures at all**: `processWebhook` takes no
    headers, so `X-Twilio-Signature` is unreachable. A working verifier exists in
    `jaiclaw-voice-call` but is not shared. Do not expose the SMS webhook to the
    internet without a proxy that verifies for you.
- **`AdminController` and `GdprController` default their role to `""`**, which
  the authorization helper treats as "any authenticated principal". Set
  `jaiclaw.gateway.admin.roles.admin` and
  `jaiclaw.compliance.gdpr.roles.operator` explicitly in production.
- **Chat approval accepts replies from any participant of the approver
  conversation unless `user-id` is set.** On Telegram and Discord the configured
  `peer-id` is the *chat*, which may be a group; without
  `jaiclaw.approval.chat.approvers[].user-id` any member can approve. Startup
  warns when it is unset. Ask in a direct message, or set it. Every approval
  reply must also quote the request's code (`yes K7Q4`), so a reply can never
  be applied to a different request than the one the approver read.

If you find a default-on configuration that should be hardened, please
report it via the email above.
