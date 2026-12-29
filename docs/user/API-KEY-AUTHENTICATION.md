# API Key Authentication

*Applies to 1.2.0 and later.*

JaiClaw's default security mode is `api-key`. This guide covers configuring
multiple keys, binding each to a tenant, a role and (since 1.5.0) a tool
profile, and the exact status codes callers receive.

**Out of the box (1.5.0+).** `jaiclaw-spring-boot-starter` depends on
`jaiclaw-security`, so every servlet web app built on it starts in `api-key`
mode. With no key configured, a key is generated on first start, written to
`jaiclaw.security.api-key-file` (default `~/.jaiclaw/api-key`, owner-only
permissions where the file system supports it), and its masked form and file
path are logged at INFO. Send it as `X-API-Key: $(cat ~/.jaiclaw/api-key)`; set
`jaiclaw.security.api-key` or `api-keys[]` to choose your own. Non-web apps (the
shell, the CLI, batch pipelines) install no filter chain.

`mode: none` keeps working when set explicitly — for local demos only. It logs
a WARN banner, refuses a non-loopback bind unless
`jaiclaw.security.allow-none-on-public-bind=true`, and refuses to start at all
when `jaiclaw.security.production=true`.

---

## 1. The model: one key, one tenant, one role

An API key is a **complete, single-purpose credential**:

- It belongs to **exactly one tenant**.
- It grants **exactly one role**.

There are deliberately no multi-tenant or multi-role keys. An operator who needs
authority in two tenants, or two roles within one tenant, holds two keys and
presents the one matching the job.

The cost is real — a caller needing two capabilities in one request cannot have
them — and it buys two things worth more: revoking a capability is deleting one
key, and a leaked key exposes exactly one (tenant, role) pair.

---

## 2. Configuration

```yaml
jaiclaw:
  tenant:
    mode: multi
    tenant-header: X-Tenant-Id      # optional; this is the default

  security:
    mode: api-key
    api-keys:
      - name: acme-admin            # operator-facing label; appears in logs
        key: ${ACME_ADMIN_KEY}      # supply via env var, not inline
        tenant-id: acme
        role: jaiclaw.admin
        tool-profile: FULL          # optional, 1.5.0+ — see §6

      - name: acme-chat
        key: ${ACME_CHAT_KEY}
        tenant-id: acme
        role: jaiclaw.user

      - name: globex-readonly
        key: ${GLOBEX_RO_KEY}
        tenant-id: globex
        role: jaiclaw.readonly
```

### Fields

| Field | Required | Notes |
|---|---|---|
| `name` | recommended | Logged on every denial. **Never** log or expose `key`. |
| `key` | one of | The key material. Use a `${ENV_VAR}` placeholder. |
| `secret-ref` | one of | `provider://vault/item/field`, resolved via the core `SecretsResolver`. |
| `tenant-id` | in multi-tenant | The one tenant this key may act for. |
| `role` | **always** | The one authority granted. **Missing role aborts startup.** |
| `tool-profile` | no | 1.5.0+. The tool profile this key grants — `NONE`, `MINIMAL`, `WEBHOOK_SAFE`, `MESSAGING`, `CODING` or `FULL`, case-insensitive (`webhook-safe` is accepted). Blank means unset. **An unknown value aborts startup**, naming the key. See §6 for the resolution order. |

### Key rotation

Duplicate `(tenant-id, role)` pairs are allowed precisely so rotation needs no
downtime — deploy the new key alongside the old, migrate callers, then remove
the old entry:

```yaml
      - name: acme-admin-2025
        key: ${ACME_ADMIN_KEY_OLD}
        tenant-id: acme
        role: jaiclaw.admin
      - name: acme-admin-2026
        key: ${ACME_ADMIN_KEY_NEW}
        tenant-id: acme
        role: jaiclaw.admin
```

Duplicate **key material** is rejected at startup — one entry would silently
shadow the other and hand a caller authority they were not meant to have.

---

## 3. Making a request

In multi-tenant mode a caller sends both headers:

```bash
curl -H "X-API-Key: $ACME_ADMIN_KEY" \
     -H "X-Tenant-Id: acme" \
     https://jaiclaw.example.com/api/chat -d '{"content":"hello"}'
```

The key says *who you are*; the header says *which tenant you are acting for*.
Both must agree.

### Status codes

| Key's `tenant-id` | `X-Tenant-Id` | Result |
|---|---|---|
| `acme` | *(absent)* | **401** `missing_tenant_id` |
| `acme` | `acme` | **200** |
| `acme` | `globex` | **403** `cross_tenant_denied` |
| *(none)* | *(anything)* | **401** `key_has_no_tenant` |
| unknown key | *(anything)* | **401** `invalid_api_key` |

**Why 401 for a missing header and 403 for a wrong one.** A missing header means
the credential is incomplete — authentication has not finished — so the response
carries a `WWW-Authenticate` challenge. A wrong header means authentication
*succeeded* and the caller is simply not authorised for that tenant. Conflating
the two hides which of the caller's problems is which.

A 403 is logged at WARN with the key name, its bound tenant, and the attempted
tenant. It is a credential reaching outside its binding, and worth alerting on.

---

## 4. Single-tenant mode

With `jaiclaw.tenant.mode: single` (the default), the tenant header is never
required or consulted, and **roles are ignored** — callers authenticate with no
authorities, exactly as before 1.2.0. Roles only become meaningful once there are
tenants to scope them to.

The legacy `jaiclaw.security.api-key` scalar continues to work here. In
multi-tenant mode it has no tenant association and is rejected with 401; a
startup WARN names the migration.

---

## 5. Diagnostics

Expose the read-only endpoint to see what the deployment loaded:

```yaml
management:
  endpoints:
    web:
      exposure:
        include: jaiclaw-api-keys,health
```

```json
GET /actuator/jaiclaw-api-keys
{
  "mode": "api-key",
  "count": 3,
  "defaultToolProfile": "MINIMAL",
  "keys": [
    {"name": "acme-admin", "tenantId": "acme", "role": "jaiclaw.admin", "source": "config"}
  ]
}
```

Since 1.5.0 each key also reports `toolProfile` — the profile it is actually
held to — and `toolProfileSource`, which says why: `key` (its own
`tool-profile`), `role-mapping`, or `default`:

```json
    {"name": "acme-admin", "tenantId": "acme", "role": "jaiclaw.admin",
     "source": "config", "toolProfile": "FULL", "toolProfileSource": "key"}
```

It reports names, tenants, roles and profiles — **never key material in any form**.

Like every actuator endpoint in this codebase it performs no authorization of its
own: front `/actuator/**` with the same auth as the rest of your admin surface.

---

## 6. Tool profiles

Since 1.5.0 every request's tool profile is **enforced**: the agent is offered
only the tools tagged with the caller's profile (intersected with the agent's
own `jaiclaw.agent.agents.<id>.tools.profile`).

### Per-key profiles (1.5.0+)

An authenticated API key's profile is resolved in this order — first match wins:

1. **The key's own `tool-profile`.**
2. **The key's `role`, mapped through `jaiclaw.security.role-mapping.role-to-profile`** —
   the same mapping JWT mode applies to token roles, so one table serves both.
   An unmapped role falls through to step 3 (not to
   `role-mapping.default-profile`, which only applies to JWT).
3. **`jaiclaw.security.default-tool-profile`.**

```yaml
jaiclaw:
  security:
    default-tool-profile: MINIMAL        # everyone else
    role-mapping:
      role-to-profile:
        jaiclaw.ops: CODING              # any key whose role is jaiclaw.ops
    api-keys:
      - name: acme-admin
        key: ${ACME_ADMIN_KEY}
        tenant-id: acme
        role: jaiclaw.admin
        tool-profile: FULL               # step 1 — this key only
      - name: acme-ops
        key: ${ACME_OPS_KEY}
        tenant-id: acme
        role: jaiclaw.ops                # step 2 — CODING
      - name: acme-chat
        key: ${ACME_CHAT_KEY}
        tenant-id: acme
        role: jaiclaw.user               # step 3 — MINIMAL
```

A key's profile may be **wider or narrower** than the default. Wider is the
point: one admin key can be `FULL` while every other caller stays on `MINIMAL`,
instead of one key forcing `default-tool-profile: FULL` on the whole
deployment. Per-key profiles apply in single-tenant mode too — unlike roles as
authorities (§4), a profile needs no tenant to be meaningful.

At startup each key whose profile is wider than the default is logged once at
INFO, by name only:

```
API key 'acme-admin' grants tool profile FULL (default MINIMAL)
```

Review those lines the way you would review an admin group's membership.

The legacy single key (`jaiclaw.security.api-key`, or the generated key) has no
role and no `tool-profile`, so it always gets `default-tool-profile`. A key
that resolves to the default carries no profile on its principal
(`JaiClawAuthentication.toolProfile()` is empty), and the gateway applies the
default — exactly the pre-1.5.0 behaviour.

A custom `ApiKeyStore` passes a key's profile through the fourth component of
`ApiKeyStore.ApiKeyIdentity(keyName, tenantId, role, toolProfile)`; the
three-argument constructor still compiles and means "no explicit profile".

### The default

Requests that carry no authenticated tool profile fall back to
`jaiclaw.security.default-tool-profile`.

```yaml
jaiclaw:
  security:
    default-tool-profile: MINIMAL    # the default since 1.5.0 (FULL through 1.4.x)
```

> **`MINIMAL` by default since 1.5.0.** Through 1.4.x this was `FULL`, which
> gave api-key callers and every channel-originated message the complete tool
> surface — shell, filesystem, browser. `MINIMAL` (`file_read`, `web_search`,
> `web_fetch`, `tool_search`, ASCII rendering, `glob`/`grep`, read-only task and
> wiki tools) is the working set. The request profile bounds the agent's own
> tool policy (`jaiclaw.agent.agents.<id>.tools.profile`) — an agent configured
> `full` still sees only `MINIMAL` tools on a request held to `MINIMAL`. A
> deployment whose api-key traffic needs custom (`FULL`-tagged) tools should
> give the keys that need them `tool-profile: FULL` (or map their role) rather
> than setting `default-tool-profile: FULL`, which logs a WARN at startup. JWT
> and OIDC callers get the profile their role / scope maps to.

The profile reaches the agent on `/api/chat` and on the OpenAI-compatible
`/v1/chat/completions` endpoint, streaming included. WebSocket sessions
(`/ws/session/**`) do not carry it yet and use the default.

The `/webhook/**` path is independently clamped to `WEBHOOK_SAFE` regardless of
this setting, because it is `permitAll` and its payload is attacker-controlled.

> **`role-mapping` before 1.5.0.** On the Spring Boot 4 line before 1.5.0,
> `jaiclaw.security.role-mapping.*` and `jaiclaw.security.jwt.*` were not bound
> from configuration — a second public constructor on their property records
> made Boot 4's record binder ignore the values — so a configured role mapping
> silently mapped nothing. Both bind in 1.5.0; check any mapping you configured
> earlier, because it now takes effect.

---

## 7. See also

- [`docs/dev/TENANT-RESOLUTION-REMEDIATION.md`](../dev/TENANT-RESOLUTION-REMEDIATION.md) — why this model exists
- [`docs/dev/LOGTO-IMPLEMENTATION-PLAN.md`](../dev/LOGTO-IMPLEMENTATION-PLAN.md) — the OIDC path that supersedes API keys for user-facing auth
