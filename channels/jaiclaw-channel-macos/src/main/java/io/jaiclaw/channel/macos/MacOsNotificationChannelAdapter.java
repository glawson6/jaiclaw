package io.jaiclaw.channel.macos;

import io.jaiclaw.channel.ChannelAdapter;
import io.jaiclaw.channel.ChannelMessage;
import io.jaiclaw.channel.ChannelMessageHandler;
import io.jaiclaw.channel.DeliveryResult;
import io.jaiclaw.channel.chunking.PlatformLimits;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.UUID;

/**
 * Outbound-only {@link ChannelAdapter} (channel id {@value #CHANNEL_ID}) that shows each message
 * as a macOS notification:
 * <pre>osascript -e 'display notification "body" with title "title" [subtitle "…"] [sound name "…"]'</pre>
 *
 * <p><b>Injection safety:</b> the command runs through {@link ProcessBuilder} in argv form — no
 * shell is involved, so shell metacharacters in the text are inert. The text is embedded in the
 * AppleScript source only as string literals produced by {@link #appleScriptString(String)},
 * which escapes backslashes and double quotes and turns line breaks/tabs into AppleScript
 * escapes (other control characters are dropped), so the text can never close the literal and
 * inject AppleScript.
 *
 * <p>A multi-line message uses its first line as the title and the rest as the body; a
 * single-line message uses the configured title. The peer id is ignored (local notification).
 * The adapter never receives messages; {@link #start} only marks it running, and
 * {@link #sendMessage} also works before {@code start}.
 */
public class MacOsNotificationChannelAdapter implements ChannelAdapter {

    private static final Logger log = LoggerFactory.getLogger(MacOsNotificationChannelAdapter.class);

    public static final String CHANNEL_ID = "macos";
    static final int MAX_TITLE = 120;
    static final int MAX_BODY = 1000;

    private final MacOsNotificationProperties properties;
    private final CommandRunner runner;
    private final boolean macOs;
    private volatile boolean running;

    public MacOsNotificationChannelAdapter(MacOsNotificationProperties properties) {
        this(properties, CommandRunner.PROCESS, MacOs.isMacOs());
    }

    /** For tests: inject the runner and the OS check. */
    public MacOsNotificationChannelAdapter(MacOsNotificationProperties properties, CommandRunner runner, boolean macOs) {
        this.properties = properties != null ? properties : MacOsNotificationProperties.defaults();
        this.runner = runner != null ? runner : CommandRunner.PROCESS;
        this.macOs = macOs;
    }

    @Override
    public String channelId() {
        return CHANNEL_ID;
    }

    @Override
    public String displayName() {
        return "macOS Notification";
    }

    @Override
    public void start(ChannelMessageHandler handler) {
        running = true; // outbound only: nothing to listen to
    }

    @Override
    public DeliveryResult sendMessage(ChannelMessage message) {
        if (!macOs) {
            return new DeliveryResult.Failure("UNSUPPORTED_OS", "macOS notifications need macOS", false);
        }
        String content = message.content();
        if (content == null || content.isBlank()) {
            return new DeliveryResult.Failure("EMPTY", "Nothing to show", false);
        }
        List<String> command = buildCommand(content);
        try {
            CommandRunner.Result result = runner.run(command, properties.timeout());
            if (result.exitCode() == 0) {
                return new DeliveryResult.Success(UUID.randomUUID().toString());
            }
            log.warn("osascript exited with {}: {}", result.exitCode(), result.output());
            return new DeliveryResult.Failure("OSASCRIPT_FAILED",
                    "osascript exit " + result.exitCode() + ": " + result.output(), true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new DeliveryResult.Failure("INTERRUPTED", "Interrupted while running osascript", true);
        } catch (Exception e) {
            log.warn("Could not run {}: {}", properties.osascriptPath(), e.toString());
            return new DeliveryResult.Failure("OSASCRIPT_ERROR", e.toString(), true);
        }
    }

    @Override
    public void stop() {
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public PlatformLimits platformLimits() {
        return new PlatformLimits(MAX_BODY);
    }

    /** The argv: {@code [osascript, -e, <script>]}. */
    List<String> buildCommand(String content) {
        return List.of(properties.osascriptPath(), "-e", buildScript(content));
    }

    /** The AppleScript source with every user-controlled value as an escaped string literal. */
    String buildScript(String content) {
        String text = content.strip();
        String title = properties.title();
        String body = text;
        int nl = text.indexOf('\n');
        if (nl > 0) {
            title = text.substring(0, nl).strip();
            body = text.substring(nl + 1).strip();
            if (body.isEmpty()) body = title;
        }
        StringBuilder script = new StringBuilder("display notification ")
                .append(appleScriptString(truncate(body, MAX_BODY)))
                .append(" with title ")
                .append(appleScriptString(truncate(title, MAX_TITLE)));
        if (properties.subtitle() != null) {
            script.append(" subtitle ").append(appleScriptString(truncate(properties.subtitle(), MAX_TITLE)));
        }
        if (properties.sound() != null) {
            script.append(" sound name ").append(appleScriptString(properties.sound()));
        }
        return script.toString();
    }

    /**
     * Quotes {@code value} as an AppleScript string literal: {@code \} → {@code \\},
     * {@code "} → {@code \"}, CR/LF → {@code \n}, TAB → {@code \t}; other control characters
     * (including DEL) are removed.
     */
    static String appleScriptString(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 2).append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> {
                    if (i + 1 < value.length() && value.charAt(i + 1) == '\n') i++;
                    sb.append("\\n");
                }
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c >= 0x20 && c != 0x7F) sb.append(c);
                }
            }
        }
        return sb.append('"').toString();
    }

    static String truncate(String s, int max) {
        if (s.length() <= max) return s;
        return s.substring(0, max - 1) + "…";
    }
}
