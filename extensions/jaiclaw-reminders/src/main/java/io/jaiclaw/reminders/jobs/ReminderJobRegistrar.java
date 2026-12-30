package io.jaiclaw.reminders.jobs;

import io.jaiclaw.core.model.CronJob;
import io.jaiclaw.cron.CronService;
import io.jaiclaw.reminders.autoconfigure.ReminderProperties;
import io.jaiclaw.reminders.delivery.ReminderDeliveryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Registers the LLM follow-up prompt jobs (agenda, follow-up, weekly review) from
 * {@code jaiclaw.reminders.jobs.*}. Each is a normal stored {@link CronJob} with a
 * {@code deliveryChannel}/{@code deliveryTarget}, so the cron {@code ChannelCronDeliveryHandler}
 * sends the agent's answer — and sends nothing when the answer is {@code NO_UPDATE}.
 *
 * <p><b>Idempotent:</b> the jobs use stable ids ({@link #AGENDA_ID}, ...). {@code CronService.addJob}
 * replaces a stored job with the same id (the JSON store is keyed by id) and cancels its old
 * timer, so registering on every startup never duplicates; the previous {@code lastRunAt} is kept.
 * A job that is disabled in configuration but still stored from an earlier run is removed.
 */
public class ReminderJobRegistrar {

    private static final Logger log = LoggerFactory.getLogger(ReminderJobRegistrar.class);

    public static final String AGENDA_ID = "jaiclaw-reminders-agenda";
    public static final String FOLLOW_UP_ID = "jaiclaw-reminders-follow-up";
    public static final String WEEKLY_REVIEW_ID = "jaiclaw-reminders-weekly-review";

    private final ReminderProperties properties;

    public ReminderJobRegistrar(ReminderProperties properties) {
        this.properties = properties != null ? properties : ReminderProperties.defaults();
    }

    /** Adds/updates the enabled jobs and removes disabled ones. Returns the registered jobs. */
    public List<CronJob> register(CronService cronService) {
        ReminderProperties.Jobs jobs = properties.jobs();
        List<CronJob> registered = new ArrayList<>();
        apply(cronService, AGENDA_ID, "Morning agenda", jobs.agenda()).ifPresent(registered::add);
        apply(cronService, FOLLOW_UP_ID, "Overdue-task follow-up", jobs.followUp()).ifPresent(registered::add);
        apply(cronService, WEEKLY_REVIEW_ID, "Weekly review", jobs.weeklyReview()).ifPresent(registered::add);
        return registered;
    }

    private Optional<CronJob> apply(CronService cronService, String id, String name, ReminderProperties.JobSpec spec) {
        Optional<CronJob> existing = cronService.getJob(id);
        if (!spec.isEnabled()) {
            if (existing.isPresent() && !cronService.isTask(id)) {
                cronService.removeJob(id);
                log.info("Reminder job '{}' is disabled — removed the stored job {}", name, id);
            }
            return Optional.empty();
        }
        CronJob job = build(id, name, spec);
        if (existing.isPresent() && existing.get().lastRunAt() != null) {
            job = job.withLastRunAt(existing.get().lastRunAt());
        }
        CronJob stored = cronService.addJob(job);
        log.info("Reminder job '{}' registered ({} {}), delivered to {}:{}", name, stored.schedule(),
                stored.timezone(), stored.deliveryChannel(), stored.deliveryTarget());
        return Optional.of(stored);
    }

    /** Builds the job without registering it. */
    public CronJob build(String id, String name, ReminderProperties.JobSpec spec) {
        String channel = spec.deliveryChannel() != null ? spec.deliveryChannel()
                : properties.defaultChannels().stream().findFirst().orElse(null);
        String target = spec.deliveryTarget();
        if (target == null && channel != null) {
            String key = channel.toLowerCase(Locale.ROOT);
            target = properties.targets().get(key);
            if (target == null && ReminderDeliveryService.TARGETLESS_CHANNELS.contains(key)) {
                target = ReminderDeliveryService.LOCAL_PEER;
            }
        }
        if (channel == null || target == null) {
            log.warn("Reminder job '{}' has no delivery channel/target (set jaiclaw.reminders.jobs.*.delivery-channel "
                    + "or default-channels + targets) — its answers will only appear in the cron history", name);
        }
        String zone = spec.timezone() != null ? spec.timezone() : properties.zone();
        return CronJob.builder()
                .id(id)
                .name(name)
                .agentId(properties.jobs().agentId())
                .schedule(spec.schedule())
                .timezone(zone)
                .prompt(ReminderPrompts.render(spec.prompt(), properties.toolPrefix(), zone))
                .deliveryChannel(channel)
                .deliveryTarget(target)
                .enabled(true)
                .build();
    }
}
