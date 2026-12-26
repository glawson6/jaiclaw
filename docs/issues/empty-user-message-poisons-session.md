# Empty user message is stored in the session and breaks every later turn

**Filed:** 2026-12-25
**Affects:** 1.4.0 (released) and `main` @ `088145a8`
**Module:** `core/jaiclaw-agent` (`AgentRuntime`); also `apps/jaiclaw-shell-commands` (`ChatCommands`)
**Severity:** high for chat channels. One empty message makes a session fail on every
turn until it is reset, and persistent session stores keep the broken session across restarts.

## Summary

`AgentRuntime.run()` accepts a null or blank `userInput`. `executeSync()` appends that
empty `UserMessage` to the session history **before** calling the model. The model call
then fails, and from then on every turn in the session fails too, because rebuilding the
history converts the stored empty message into a Spring AI `UserMessage(null)`, which throws.

## Reproduce

In the JaiClaw shell (`jaiclaw-shell` 1.4.0), type `chat` without `--message`:

```
shell:> chat "hello"
ERROR io.jaiclaw.agent.AgentRuntime : Agent execution failed for session default
java.lang.IllegalArgumentException: text cannot be null or empty
    at org.springframework.ai.chat.client.DefaultChatClient$DefaultChatClientRequestSpec.user(DefaultChatClient.java:1130)
    at io.jaiclaw.agent.AgentRuntime.executeSync(AgentRuntime.java:557)

shell:> chat 'hello'        <- any later message in the same session
ERROR io.jaiclaw.agent.AgentRuntime : Agent execution failed for session default
java.lang.IllegalArgumentException: Content must not be null for SYSTEM or USER messages
    at org.springframework.ai.chat.messages.UserMessage.<init>(UserMessage.java:44)
    at io.jaiclaw.agent.AgentRuntime.toSpringAiMessage(AgentRuntime.java:806)
    at io.jaiclaw.agent.AgentRuntime.executeSync(AgentRuntime.java:458)
```

`chat` declares `@Option(longName = "message")`, so a bare `chat "hello"` binds
`message = null`. Only `new-session` recovers.

Minimal reproduction at the runtime level: call `agentRuntime.run(null, context)` (or
`run("", context)`) once, then `run("hello", context)` with the same session key. The
second call fails.

## Root cause

All line numbers are `core/jaiclaw-agent/src/main/java/io/jaiclaw/agent/AgentRuntime.java` at `088145a8`.

1. **No input validation.** `run(String, List<MediaAttachment>, AgentRuntimeContext)`
   (line 269) logs `input length=-1` for null input and proceeds.
2. **Stored before it is used.** `executeSync()` step 5 (lines 463-473) builds a
   `UserMessage` with `.content(userInput)` and calls
   `sessionManager.appendMessage(...)` unless the context is stateless. This happens
   before the LLM call, so the bad message is persisted even though the call then fails.
3. **The LLM call rejects it.** Line 557: `.user(userInput)` throws
   `text cannot be null or empty`. The exception is caught in `run()` (line 281) and
   turned into the reply "I encountered an error: …", but the session already holds the
   empty message.
4. **History replay throws on every later turn.** Step 4 (line 458) maps
   `session.messages()` through `toSpringAiMessage()`. Line 806,
   `new org.springframework.ai.chat.messages.UserMessage(u.content())`, throws for null
   content. Each turn fails here before reaching the model.

The same applies to the history replay used by compaction (around line 441), since it
reads the same session messages.

## Impact

- **Shell:** any `chat` typed without `--message`.
- **Chat channels (likely, not yet reproduced):** `TelegramAdapter` sets `text = ""` for a
  photo or document with no caption and still dispatches it because it has attachments.
  `GatewayService` (around line 261) passes `body = ""` to `agentRuntime.run()`. Unless
  `jaiclaw.gateway.auto-vision` is on and the attachment becomes media, the agent gets an
  empty string with no media, stores it, and the user's session with that bot is broken
  from then on. Other adapters that can deliver attachment-only or empty messages are
  probably affected the same way.
- **Persistent session backends** (Redis, H2, JSON file) keep the poisoned session across
  restarts.

## Fix

Three parts. Parts 1 and 2 are required; part 3 is a usability fix in the shell.

### 1. Reject empty input before touching the session (`AgentRuntime`)

In `run(String, List<MediaAttachment>, AgentRuntimeContext)`, when `userInput` is null or
blank **and** `media` is empty, return a completed future with an `AssistantMessage`
explaining that the message was empty (for example: "I didn't receive any text. Send a
message, or attach a caption to the file."). Do not call `executeSync()`, and do not
append anything to the session.

When `userInput` is blank but media is present, normalise null to `""` and keep going.
Check that the Spring AI calls on that path (`.user(userInput)` at line 557 and the media
branch after it) accept empty text with media. If they don't, pass a short placeholder
such as `"(attachment)"` instead.

### 2. Make history replay tolerate bad entries (`toSpringAiMessage`)

`toSpringAiMessage()` must not throw on a stored `UserMessage` with null or blank content.
Skip such messages when they have no media (filter them out of `historyMessages`), and
use `""` for the text when they do have media. This repairs sessions that are already
poisoned, including persisted ones, without a reset. Apply the same rule to
`SystemMessage` and `AssistantMessage` if their conversions can see null content, and to
the compaction path.

### 3. Require `--message` in the shell (`ChatCommands`)

`apps/jaiclaw-shell-commands/src/main/java/io/jaiclaw/shell/commands/ChatCommands.java:40`:
mark the option required (`@Option(longName = "message", required = true, ...)`), so a bare
`chat "hello"` fails with a Spring Shell usage error instead of sending null. Also return
a clear message from `chat()` if the value is blank. Making the message a positional
argument (so `chat hello world` works) would be nicer; only do it if Spring Shell 4.0.x
supports it cleanly alongside the existing `--message` form.

## Tests (Spock)

Add to `core/jaiclaw-agent/src/test/groovy/io/jaiclaw/agent/AgentRuntimeSpec.groovy`:

- `run(null, ctx)` and `run("   ", ctx)` with no media: returns the empty-input reply,
  does not call the chat model, and leaves the session's message list unchanged.
- A session that already contains a `UserMessage` with null content (seed it through the
  `SessionManager`): `run("hello", ctx)` succeeds, and the prompt sent to the model has no
  null-content message.
- Blank text **with** media: reaches the model (not rejected), and no exception.
- Stateless contexts: same behaviour, nothing appended.

Add to `apps/jaiclaw-shell-commands/src/test/groovy/io/jaiclaw/shell/commands/ChatCommandsSpec.groovy`:

- `chat(null)` and `chat("")` return the usage/empty message and never call `AgentRuntime.run`.

If feasible, a gateway-level spec: an inbound `ChannelMessage` with empty content and one
attachment (auto-vision off) does not poison the session.

## Acceptance criteria

- No code path stores a user message with null or blank text and no media.
- A session that already contains one keeps working.
- The shell rejects `chat` without a message instead of sending null.
- `./mvnw -o -pl core/jaiclaw-agent,apps/jaiclaw-shell-commands -am test` passes.
- `CHANGELOG.md` entry under the next release.

## Notes for whoever fixes this

- The working tree has a large uncommitted change in progress (calendar, cron, reminders,
  skills scanner, Telegram channel). **Leave it alone.** In particular,
  `channels/jaiclaw-channel-telegram/.../TelegramAdapter.java` has uncommitted edits; this
  fix should not need to touch it. Work on a branch or worktree off `main` and only commit
  your own files.
- `AgentRuntime.java`, `GatewayService.java` and `ChatCommands.java` have no uncommitted
  changes as of filing.
- `core/jaiclaw-core/.../TenantIsolationGuardSpec` currently fails on that uncommitted
  work (an untracked `InMemoryReminderProvider`). Exclude it when running the full build
  (`-Dtest='!TenantIsolationGuardSpec' -Dsurefire.failIfNoSpecifiedTests=false`) unless
  that work has landed.

## Found by

Reproduced on 2026-12-25 with a JBang launcher around `io.jaiclaw:jaiclaw-shell:1.4.0`
(`/Users/tap/dev/workspaces/tmp/jaiclaw-test`) against a local llama.cpp server. That
launcher works around the bug by skipping blank lines in its own chat loop.
