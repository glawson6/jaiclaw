package io.jaiclaw.reminders.autoconfigure;

import io.jaiclaw.reminders.jobs.ReminderPrompts;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Settings for {@code jaiclaw-reminders}, bound under {@code jaiclaw.reminders}.
 *
 * @param enabled             turn the whole module off with {@code false} (default true)
 * @param tenantId            tenant whose reminders are dispatched (default {@code default})
 * @param dispatchSchedule    cron expression of the dispatcher task (default every minute, {@code * * * * *})
 * @param lookback            how far back a due reminder is still delivered (default 60m); older
 *                            missed reminders are left alone
 * @param batchLimit          max reminders handled per run (default 50)
 * @param defaultChannels     channels used when a reminder names none (default empty)
 * @param targets             channel id to peer id: telegram chat id, e-mail address, ...
 *                            ({@code macos} needs none)
 * @param zone                time zone for message times and LLM jobs (default the system zone)
 * @param providerTimeout     max wait for each ReminderProvider call (default 30s)
 * @param maxDeliveryAttempts how often a reminder whose delivery failed on every channel is
 *                            re-armed and retried before giving up (default 3)
 * @param toolPrefix          prefix of the calendar tool names the LLM jobs refer to, e.g.
 *                            {@code calendar_} for remote MCP tools registered with a prefix (default none)
 * @param escalation          re-send of unacknowledged reminders (off by default)
 * @param jobs                LLM follow-up prompt jobs (each off by default)
 */
@ConfigurationProperties(prefix = "jaiclaw.reminders")
public record ReminderProperties(
        Boolean enabled,
        String tenantId,
        String dispatchSchedule,
        Duration lookback,
        Integer batchLimit,
        List<String> defaultChannels,
        Map<String, String> targets,
        String zone,
        Duration providerTimeout,
        Integer maxDeliveryAttempts,
        String toolPrefix,
        Escalation escalation,
        Jobs jobs
) {
    public static final String DEFAULT_TENANT = "default";
    public static final String DEFAULT_DISPATCH_SCHEDULE = "* * * * *";

    public ReminderProperties {
        if (enabled == null) enabled = true;
        if (tenantId == null || tenantId.isBlank()) tenantId = DEFAULT_TENANT;
        if (dispatchSchedule == null || dispatchSchedule.isBlank()) dispatchSchedule = DEFAULT_DISPATCH_SCHEDULE;
        if (lookback == null || lookback.isNegative() || lookback.isZero()) lookback = Duration.ofMinutes(60);
        if (batchLimit == null || batchLimit < 1) batchLimit = 50;
        defaultChannels = normalizeChannels(defaultChannels);
        targets = normalizeTargets(targets);
        if (zone == null || zone.isBlank()) zone = ZoneId.systemDefault().getId();
        if (providerTimeout == null || providerTimeout.isNegative() || providerTimeout.isZero()) {
            providerTimeout = Duration.ofSeconds(30);
        }
        if (maxDeliveryAttempts == null || maxDeliveryAttempts < 1) maxDeliveryAttempts = 3;
        if (toolPrefix == null) toolPrefix = "";
        if (escalation == null) escalation = Escalation.defaults();
        if (jobs == null) jobs = Jobs.defaults();
    }

    public static ReminderProperties defaults() {
        return new ReminderProperties(null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    /** {@link #zone()} as a {@link ZoneId}; an invalid id fails fast. */
    public ZoneId zoneId() {
        try {
            return ZoneId.of(zone);
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("jaiclaw.reminders.zone: invalid time zone '" + zone + "'", e);
        }
    }

    static List<String> normalizeChannels(List<String> channels) {
        if (channels == null) return List.of();
        return channels.stream()
                .filter(c -> c != null && !c.isBlank())
                .map(c -> c.trim().toLowerCase(Locale.ROOT))
                .distinct()
                .toList();
    }

    static Map<String, String> normalizeTargets(Map<String, String> targets) {
        if (targets == null) return Map.of();
        Map<String, String> out = new LinkedHashMap<>();
        targets.forEach((k, v) -> {
            if (k != null && v != null && !v.isBlank()) out.put(k.trim().toLowerCase(Locale.ROOT), v.trim());
        });
        return Map.copyOf(out);
    }

    /**
     * Escalation of reminders that were delivered but not acknowledged.
     *
     * @param enabled  default false
     * @param after    how long after delivery an unacknowledged reminder is escalated (default 15m)
     * @param channels ordered channels; the escalation goes to the first one that accepts it.
     *                 Empty means the reminder's own channels
     * @param schedule cron expression of the escalation task (default every minute)
     * @param maxAge   reminders delivered longer ago than this are never escalated (default 24h), so
     *                 turning escalation on does not flood old reminders
     */
    public record Escalation(Boolean enabled, Duration after, List<String> channels, String schedule, Duration maxAge) {
        public Escalation {
            if (enabled == null) enabled = false;
            if (after == null || after.isNegative()) after = Duration.ofMinutes(15);
            channels = normalizeChannels(channels);
            if (schedule == null || schedule.isBlank()) schedule = DEFAULT_DISPATCH_SCHEDULE;
            if (maxAge == null || maxAge.isNegative() || maxAge.isZero()) maxAge = Duration.ofHours(24);
        }

        public static Escalation defaults() {
            return new Escalation(null, null, null, null, null);
        }
    }

    /**
     * LLM prompt jobs. Each is a normal stored {@code CronJob} whose response is delivered by the
     * cron delivery handler to {@code delivery-channel}/{@code delivery-target}.
     *
     * @param agentId      agent that runs the prompts (default {@code default})
     * @param agenda       morning agenda, default {@code 0 7 * * MON-FRI}
     * @param followUp     overdue-task follow-up, default {@code 0 17 * * *}
     * @param weeklyReview weekly review, default {@code 0 18 * * SUN}
     */
    public record Jobs(String agentId, JobSpec agenda, JobSpec followUp, JobSpec weeklyReview) {
        public Jobs {
            if (agentId == null || agentId.isBlank()) agentId = "default";
            agenda = JobSpec.withDefaults(agenda, "0 7 * * MON-FRI", ReminderPrompts.AGENDA);
            followUp = JobSpec.withDefaults(followUp, "0 17 * * *", ReminderPrompts.FOLLOW_UP);
            weeklyReview = JobSpec.withDefaults(weeklyReview, "0 18 * * SUN", ReminderPrompts.WEEKLY_REVIEW);
        }

        public static Jobs defaults() {
            return new Jobs(null, null, null, null);
        }
    }

    /**
     * One LLM job.
     *
     * @param enabled         default false
     * @param schedule        cron expression
     * @param timezone        zone the schedule runs in (default {@code jaiclaw.reminders.zone})
     * @param deliveryChannel channel for the answer (default the first of {@code default-channels})
     * @param deliveryTarget  peer id (default {@code targets.<delivery-channel>})
     * @param prompt          prompt text; {@code {tool:name}} becomes the prefixed tool name and
     *                        {@code {zone}} the time zone
     */
    public record JobSpec(Boolean enabled, String schedule, String timezone,
                          String deliveryChannel, String deliveryTarget, String prompt) {

        static JobSpec withDefaults(JobSpec spec, String defaultSchedule, String defaultPrompt) {
            if (spec == null) return new JobSpec(false, defaultSchedule, null, null, null, defaultPrompt);
            return new JobSpec(
                    spec.enabled() != null && spec.enabled(),
                    spec.schedule() == null || spec.schedule().isBlank() ? defaultSchedule : spec.schedule(),
                    blankToNull(spec.timezone()),
                    spec.deliveryChannel() == null || spec.deliveryChannel().isBlank()
                            ? null : spec.deliveryChannel().trim().toLowerCase(Locale.ROOT),
                    blankToNull(spec.deliveryTarget()),
                    spec.prompt() == null || spec.prompt().isBlank() ? defaultPrompt : spec.prompt());
        }

        public boolean isEnabled() {
            return enabled != null && enabled;
        }

        private static String blankToNull(String s) {
            return s == null || s.isBlank() ? null : s.trim();
        }
    }
}
