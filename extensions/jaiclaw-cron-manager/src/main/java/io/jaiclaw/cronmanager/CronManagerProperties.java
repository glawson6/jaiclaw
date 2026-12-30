package io.jaiclaw.cronmanager;

import io.jaiclaw.core.tool.ToolProfile;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Cron Manager settings under {@code jaiclaw.cron.manager}.
 *
 * <p>{@code enabled} itself is read by {@code @ConditionalOnProperty} on the auto-configuration
 * and is not bound here.
 *
 * @param maxToolProfile operator ceiling for every job's tool profile
 *                       ({@code jaiclaw.cron.manager.max-tool-profile}, default
 *                       {@link #DEFAULT_MAX_TOOL_PROFILE MESSAGING}). A job created above it is
 *                       clamped down, and a stored job above it runs at the ceiling (SEV-067).
 *                       FULL must be set explicitly.
 */
@ConfigurationProperties(prefix = "jaiclaw.cron.manager")
public record CronManagerProperties(ToolProfile maxToolProfile) {

    /** Ceiling applied when {@code max-tool-profile} is not set. */
    public static final ToolProfile DEFAULT_MAX_TOOL_PROFILE = ToolProfile.MESSAGING;

    public CronManagerProperties {
        if (maxToolProfile == null) maxToolProfile = DEFAULT_MAX_TOOL_PROFILE;
    }

    /** Programmatic defaults (tests, builders) — the binder never sees this. */
    public static CronManagerProperties defaults() {
        return new CronManagerProperties(DEFAULT_MAX_TOOL_PROFILE);
    }
}
