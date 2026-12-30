package io.jaiclaw.channel.macos;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Settings of the macOS notification channel, bound under {@code jaiclaw.channels.macos}.
 *
 * @param enabled       turn the channel on (default false); it only activates on macOS
 * @param title         notification title for single-line messages (default {@code JaiClaw});
 *                      a multi-line message uses its first line as the title
 * @param subtitle      optional subtitle
 * @param sound         optional sound name from {@code /System/Library/Sounds}, e.g. {@code Glass}
 * @param osascriptPath path of {@code osascript} (default {@code /usr/bin/osascript})
 * @param timeout       max time osascript may run (default 10s)
 */
@ConfigurationProperties(prefix = "jaiclaw.channels.macos")
public record MacOsNotificationProperties(
        Boolean enabled,
        String title,
        String subtitle,
        String sound,
        String osascriptPath,
        Duration timeout
) {
    public MacOsNotificationProperties {
        if (enabled == null) enabled = false;
        if (title == null || title.isBlank()) title = "JaiClaw";
        if (subtitle != null && subtitle.isBlank()) subtitle = null;
        if (sound != null && sound.isBlank()) sound = null;
        if (osascriptPath == null || osascriptPath.isBlank()) osascriptPath = "/usr/bin/osascript";
        if (timeout == null || timeout.isNegative() || timeout.isZero()) timeout = Duration.ofSeconds(10);
    }

    public static MacOsNotificationProperties defaults() {
        return new MacOsNotificationProperties(null, null, null, null, null, null);
    }
}
