# macOS notification channel

*Since 2.0.0.* Module: `jaiclaw-channel-macos`. Channel id: `macos`.

This channel shows each outgoing message as a macOS notification. It is **outbound only**:
it never receives messages. It is meant for a JaiClaw app running on your own Mac, such as a
personal assistant or [reminders](REMINDERS.md). It is not for servers.

```xml
<dependency>
    <groupId>io.jaiclaw</groupId>
    <artifactId>jaiclaw-channel-macos</artifactId>
</dependency>
```

`jaiclaw-starter-reminders` already includes it.

## Configuration

```yaml
jaiclaw:
  channels:
    macos:
      enabled: true          # default false
      title: JaiClaw         # used for single-line messages
      subtitle: Reminders    # optional
      sound: Glass           # optional, a name from /System/Library/Sounds
      osascript-path: /usr/bin/osascript
      timeout: 10s
```

The channel only activates on macOS. It is skipped on other systems even when `enabled: true`,
so the same configuration is safe in a container.

## Behaviour

- **Multi-line messages:** the first line becomes the title and the rest the body. A
  single-line message uses the configured `title`.
- **Peer id:** ignored. The notification goes to the logged-in user's Mac. A reminder target
  for `macos` therefore needs no value.
- **Sending:** the message is shown with `osascript -e 'display notification …'`. A failure
  or a timeout is returned as a failed delivery, so callers such as the reminder dispatcher
  can try another channel.

## Security

- **No shell:** the command runs through `ProcessBuilder` in argv form, so shell
  metacharacters in a message have no effect.
- **No AppleScript injection:** the message text goes into the AppleScript only as escaped
  string literals. Backslashes and quotes are escaped, line breaks and tabs become AppleScript
  escapes, and other control characters are dropped. A message can't end the string and run
  its own AppleScript.

## Permissions

macOS shows these notifications as coming from the app that ran `osascript`: Terminal, your
IDE, or the Java launcher of a background service. If nothing appears, allow notifications
for that app in **System Settings → Notifications**, and check that Focus mode isn't hiding
them.
