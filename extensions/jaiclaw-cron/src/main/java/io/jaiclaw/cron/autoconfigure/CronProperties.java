package io.jaiclaw.cron.autoconfigure;

import io.jaiclaw.core.tool.ToolProfile;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.time.Duration;

/**
 * Settings for the {@code jaiclaw-cron} auto-configuration, bound under {@code jaiclaw.cron}.
 *
 * @param enabled         turn the auto-configured {@code CronService} off with {@code false} (default true)
 * @param storePath       JSON file for {@code JsonFileCronJobStore}
 *                        (default {@code ${user.home}/.jaiclaw/cron/jobs.json})
 * @param maxConcurrent   scheduler threads / jobs that may run at once (default 5)
 * @param timeout         per-run timeout, enforced: a longer run is interrupted and recorded as a
 *                        failure ("timed out after Ns"); 0 disables it (default 600s)
 * @param missedRunGrace  how late a one-shot job may still fire; older ones are disabled (default 1h)
 * @param toolProfile     tool profile for prompt jobs run through the agent (default MINIMAL)
 * @param maxHistory      results kept in the in-memory run history (default 1000)
 */
@ConfigurationProperties(prefix = "jaiclaw.cron")
public record CronProperties(
        Boolean enabled,
        String storePath,
        Integer maxConcurrent,
        Duration timeout,
        Duration missedRunGrace,
        ToolProfile toolProfile,
        Integer maxHistory
) {
    public CronProperties {
        if (enabled == null) enabled = true;
        if (storePath == null || storePath.isBlank()) {
            storePath = Path.of(System.getProperty("user.home"), ".jaiclaw", "cron", "jobs.json").toString();
        }
        if (maxConcurrent == null || maxConcurrent < 1) maxConcurrent = 5;
        if (timeout == null) timeout = Duration.ofSeconds(600);
        if (missedRunGrace == null) missedRunGrace = Duration.ofHours(1);
        if (toolProfile == null) toolProfile = ToolProfile.MINIMAL;
        if (maxHistory == null || maxHistory < 1) maxHistory = 1000;
    }

    public static CronProperties defaults() {
        return new CronProperties(null, null, null, null, null, null, null);
    }
}
