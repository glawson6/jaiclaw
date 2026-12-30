package io.jaiclaw.reminders.dispatch;

import io.jaiclaw.calendar.model.CalendarEvent;
import io.jaiclaw.calendar.model.Reminder;
import io.jaiclaw.calendar.model.ReminderStatus;
import io.jaiclaw.calendar.provider.ReminderProvider;
import io.jaiclaw.core.model.CronJob;
import io.jaiclaw.cron.CronService;
import io.jaiclaw.cron.CronTask;
import io.jaiclaw.cron.delivery.ChannelCronDeliveryHandler;
import io.jaiclaw.reminders.autoconfigure.ReminderProperties;
import io.jaiclaw.reminders.delivery.DeliveryReport;
import io.jaiclaw.reminders.delivery.ReminderDeliveryService;
import io.jaiclaw.reminders.delivery.ReminderNotice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Optional code cron task ({@code jaiclaw.reminders.escalation.enabled=true}) that re-sends
 * reminders which were delivered but not acknowledged.
 *
 * <p>Eligible: status SENT, {@code ackedAt} null, {@code sentAt} older than
 * {@code escalation.after} but younger than {@code escalation.max-age}, and not yet escalated
 * for this {@code sentAt}. Snoozing and re-firing a reminder gives it a new {@code sentAt}, so
 * each delivery can be escalated once. Recurring reminders are re-armed (PENDING) by
 * {@code markSent}, so they are never SENT and never escalated. Reminders of tasks that are
 * already completed are skipped.
 *
 * <p>The escalation goes to {@code escalation.channels} in order and stops at the first channel
 * that accepts it ("next channel", e.g. telegram → email); with no channels configured it goes
 * to the reminder's own channels.
 *
 * <h2>Tracking — "once"</h2>
 * Before sending, the escalator writes {@code escalation.forSentAt} / {@code escalation.at} into
 * the reminder's metadata with {@code updateReminder} (a metadata-only update does not change
 * the status), and also remembers the reminder in a local in-memory set. If the provider cannot
 * store metadata (throws), the local set alone prevents repeats for the life of the process; after
 * a restart such a reminder could be escalated once more, bounded by {@code max-age}.
 * Unlike the dispatcher's atomic {@code markSent} claim, this metadata write is not a
 * compare-and-set: two instances running escalation at the same instant could both send. Enable
 * escalation on one instance if that matters.
 */
public class ReminderEscalator implements CronTask {

    private static final Logger log = LoggerFactory.getLogger(ReminderEscalator.class);

    public static final String JOB_ID = "jaiclaw-reminders-escalate";

    private final ReminderProvider provider;
    private final ReminderDeliveryService delivery;
    private final ReminderProperties properties;
    private final Clock clock;
    /** {@code reminderId|sentAt} of escalations sent (or claimed) by this process. */
    private final Set<String> escalated = ConcurrentHashMap.newKeySet();

    public ReminderEscalator(ReminderProvider provider, ReminderDeliveryService delivery,
                             ReminderProperties properties, Clock clock) {
        this.provider = provider;
        this.delivery = delivery;
        this.properties = properties != null ? properties : ReminderProperties.defaults();
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    public CronJob jobDefinition() {
        return CronJob.builder()
                .id(JOB_ID)
                .name("Reminder escalation")
                .schedule(properties.escalation().schedule())
                .timezone(properties.zone())
                .enabled(true)
                .build();
    }

    public CronJob register(CronService cronService) {
        CronJob job = cronService.addTask(jobDefinition(), this);
        log.info("Reminder escalation registered: after {}, channels {}", properties.escalation().after(),
                properties.escalation().channels().isEmpty() ? "(reminder's own)" : properties.escalation().channels());
        return job;
    }

    @Override
    public String run(CronJob job) {
        return escalate();
    }

    /** One escalation pass at the current clock time. */
    public String escalate() {
        Instant now = clock.instant();
        String tenant = properties.tenantId();
        ReminderProperties.Escalation cfg = properties.escalation();
        Instant sentBefore = now.minus(cfg.after());
        Instant notOlderThan = now.minus(cfg.maxAge());

        List<Reminder> candidates = ProviderCalls.blockList(
                provider.listReminders(tenant, null, ReminderStatus.SENT, null), properties.providerTimeout())
                .stream()
                .filter(r -> r.status() == ReminderStatus.SENT)
                .filter(r -> r.ackedAt() == null)
                .filter(r -> r.sentAt() != null && !r.sentAt().isAfter(sentBefore) && r.sentAt().isAfter(notOlderThan))
                .filter(r -> !alreadyEscalated(r))
                .limit(properties.batchLimit())
                .toList();
        if (candidates.isEmpty()) {
            return ChannelCronDeliveryHandler.NO_UPDATE;
        }

        int sent = 0, failed = 0, skipped = 0;
        for (Reminder reminder : candidates) {
            Optional<CalendarEvent> event = delivery.resolveEvent(reminder);
            if (event.isPresent() && event.get().isTask() && event.get().completedAt() != null) {
                markLocally(reminder);
                skipped++;
                continue;
            }
            claim(tenant, reminder, now);
            List<String> channels = cfg.channels().isEmpty() ? delivery.resolveChannels(reminder) : cfg.channels();
            ReminderNotice notice = delivery.prepare(reminder, event.orElse(null), now).asEscalation();
            DeliveryReport report = delivery.deliverFirstSuccessful(notice, channels);
            if (report.anySucceeded()) {
                sent++;
                recordChannel(tenant, reminder, report.succeededChannels().getFirst());
            } else {
                failed++;
                log.error("Escalation of reminder {} ('{}') failed on every channel: {}",
                        reminder.id(), reminder.title(), report.failureSummary());
            }
        }
        String summary = "Escalations eligible=" + candidates.size() + " sent=" + sent
                + " failed=" + failed + " skipped=" + skipped;
        log.info(summary);
        return summary;
    }

    private boolean alreadyEscalated(Reminder r) {
        if (escalated.contains(key(r))) return true;
        Object forSentAt = r.metadata().get(ReminderMetadata.ESCALATED_FOR_SENT_AT);
        return forSentAt != null && forSentAt.toString().equals(r.sentAt().toString());
    }

    /** Records the escalation before sending, so a crash or a second run does not repeat it. */
    private void claim(String tenant, Reminder reminder, Instant now) {
        markLocally(reminder);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put(ReminderMetadata.ESCALATED_FOR_SENT_AT, reminder.sentAt().toString());
        metadata.put(ReminderMetadata.ESCALATED_AT, ReminderMetadata.iso(now));
        updateMetadata(tenant, reminder, metadata);
    }

    private void recordChannel(String tenant, Reminder reminder, String channel) {
        updateMetadata(tenant, reminder, Map.of(ReminderMetadata.ESCALATED_CHANNEL, channel));
    }

    private void updateMetadata(String tenant, Reminder reminder, Map<String, Object> metadata) {
        try {
            ProviderCalls.block(provider.updateReminder(tenant, reminder.id(), Map.of("metadata", metadata)),
                    properties.providerTimeout());
        } catch (RuntimeException e) {
            log.warn("Reminder {}: could not store escalation metadata ({}); tracking it in memory only",
                    reminder.id(), e.toString());
        }
    }

    private void markLocally(Reminder r) {
        escalated.add(key(r));
    }

    private static String key(Reminder r) {
        return r.id() + "|" + r.sentAt();
    }
}
