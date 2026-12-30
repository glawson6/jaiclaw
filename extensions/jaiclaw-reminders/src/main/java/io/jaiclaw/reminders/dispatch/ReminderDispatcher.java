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
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Code cron task (no LLM) that delivers due reminders. Registered with
 * {@link CronService#addTask} under {@link #JOB_ID} on every startup.
 *
 * <h2>Each run</h2>
 * <ol>
 *   <li>{@code listDueReminders(tenant, now, lookback, batchLimit)}.</li>
 *   <li>For each reminder, <b>claim first</b>: {@code markSent(tenant, id, now, channels)}.
 *       A {@code ReminderConflictException} means another instance (or an earlier run) already
 *       claimed it — skipped silently. Any other claim error: not sent, retried next run.</li>
 *   <li>Deliver via {@link ReminderDeliveryService} to the resolved channels.</li>
 * </ol>
 * Claim-before-send makes delivery <b>at most once</b> across instances: a crash between claim
 * and send loses that one message rather than duplicating it.
 *
 * <h2>Delivery failed on every channel after the claim</h2>
 * The reminder is already SENT, so it would never fire again. The dispatcher logs ERROR,
 * records a {@link DeliveryFailure} (see {@link #recentFailures()}) and writes
 * {@code delivery.attempts / lastError / lastFailedAt} into the reminder's metadata, then:
 * <ul>
 *   <li><b>One-off reminder, attempts &lt; {@code max-delivery-attempts}:</b> re-armed — back to
 *       PENDING (or SNOOZED with its previous {@code snoozedUntil} if it was snoozed), so the next
 *       run retries it. The retry window is still bounded by {@code lookback}.</li>
 *   <li><b>Attempts exhausted:</b> left SENT with {@code delivery.failed=true} ("gave up").</li>
 *   <li><b>Recurring reminder:</b> {@code markSent} already advanced it to the next occurrence,
 *       so the missed occurrence is not replayed (re-arming would restart the RRULE series);
 *       only the metadata and the ERROR log record it.</li>
 * </ul>
 *
 * <p>Returns a one-line summary for the cron history, or {@code NO_UPDATE} when nothing was due.
 * The task job has no delivery channel, so the summary is never sent anywhere.
 */
public class ReminderDispatcher implements CronTask {

    private static final Logger log = LoggerFactory.getLogger(ReminderDispatcher.class);

    public static final String JOB_ID = "jaiclaw-reminders-dispatch";
    private static final int MAX_RECENT_FAILURES = 100;

    private final ReminderProvider provider;
    private final ReminderDeliveryService delivery;
    private final ReminderProperties properties;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean();
    private final Deque<DeliveryFailure> recentFailures = new ArrayDeque<>();

    public ReminderDispatcher(ReminderProvider provider, ReminderDeliveryService delivery,
                              ReminderProperties properties, Clock clock) {
        this.provider = provider;
        this.delivery = delivery;
        this.properties = properties != null ? properties : ReminderProperties.defaults();
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    /** The task job definition: id {@link #JOB_ID}, {@code dispatch-schedule}, no prompt, no delivery. */
    public CronJob jobDefinition() {
        return CronJob.builder()
                .id(JOB_ID)
                .name("Reminder dispatcher")
                .schedule(properties.dispatchSchedule())
                .timezone(properties.zone())
                .enabled(true)
                .build();
    }

    /** Registers (or replaces) the task job. Idempotent. */
    public CronJob register(CronService cronService) {
        CronJob job = cronService.addTask(jobDefinition(), this);
        log.info("Reminder dispatcher registered for tenant '{}' (schedule '{}', lookback {}, default channels {})",
                properties.tenantId(), properties.dispatchSchedule(), properties.lookback(),
                properties.defaultChannels());
        return job;
    }

    @Override
    public String run(CronJob job) {
        return dispatch();
    }

    /** One dispatcher pass at the current clock time. */
    public String dispatch() {
        if (!running.compareAndSet(false, true)) {
            log.debug("Reminder dispatch already running — skipping this tick");
            return ChannelCronDeliveryHandler.NO_UPDATE;
        }
        try {
            return dispatchAt(clock.instant());
        } finally {
            running.set(false);
        }
    }

    private String dispatchAt(Instant now) {
        String tenant = properties.tenantId();
        List<Reminder> due = ProviderCalls.blockList(
                provider.listDueReminders(tenant, now, properties.lookback(), properties.batchLimit()),
                properties.providerTimeout());
        if (due.isEmpty()) {
            return ChannelCronDeliveryHandler.NO_UPDATE;
        }

        int sent = 0, skipped = 0, failed = 0, claimErrors = 0;
        for (Reminder reminder : due) {
            switch (handle(tenant, reminder, now)) {
                case SENT -> sent++;
                case SKIPPED -> skipped++;
                case FAILED -> failed++;
                case CLAIM_ERROR -> claimErrors++;
            }
        }
        String summary = "Reminders due=" + due.size() + " sent=" + sent + " skipped=" + skipped
                + " failed=" + failed + (claimErrors > 0 ? " claimErrors=" + claimErrors : "");
        if (failed > 0 || claimErrors > 0) {
            log.warn(summary);
        } else {
            log.info(summary);
        }
        return summary;
    }

    private enum Outcome { SENT, SKIPPED, FAILED, CLAIM_ERROR }

    private Outcome handle(String tenant, Reminder reminder, Instant now) {
        List<String> channels = delivery.resolveChannels(reminder);

        // 1. Claim first. Losing the race is normal with several instances.
        try {
            ProviderCalls.block(provider.markSent(tenant, reminder.id(), now, channels), properties.providerTimeout());
        } catch (RuntimeException e) {
            if (ProviderCalls.isConflict(e)) {
                log.debug("Reminder {} already claimed elsewhere — skipped", reminder.id());
                return Outcome.SKIPPED;
            }
            log.warn("Reminder {}: claim (markSent) failed, will retry next run: {}", reminder.id(), e.toString());
            return Outcome.CLAIM_ERROR;
        }

        // 2. A completed task needs no reminder (the calendar normally cancels these already).
        Optional<CalendarEvent> event = delivery.resolveEvent(reminder);
        if (event.isPresent() && event.get().isTask() && event.get().completedAt() != null) {
            log.info("Reminder {}: task '{}' is already completed — not sent", reminder.id(), event.get().title());
            return Outcome.SKIPPED;
        }

        // 3. Deliver.
        if (channels.isEmpty()) {
            log.error("Reminder {} ('{}') has no channels and jaiclaw.reminders.default-channels is empty",
                    reminder.id(), reminder.title());
        }
        ReminderNotice notice = delivery.prepare(reminder, event.orElse(null), now);
        DeliveryReport report = delivery.deliver(notice, channels);
        if (report.anySucceeded()) {
            return Outcome.SENT;
        }
        onUndelivered(tenant, reminder, report, now);
        return Outcome.FAILED;
    }

    private void onUndelivered(String tenant, Reminder reminder, DeliveryReport report, Instant now) {
        int attempt = ReminderMetadata.intValue(reminder.metadata(), ReminderMetadata.DELIVERY_ATTEMPTS) + 1;
        String detail = report.failureSummary();
        boolean recurring = reminder.isRecurring();
        boolean rearm = !recurring && attempt < properties.maxDeliveryAttempts();

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put(ReminderMetadata.DELIVERY_ATTEMPTS, attempt);
        metadata.put(ReminderMetadata.DELIVERY_LAST_ERROR, detail);
        metadata.put(ReminderMetadata.DELIVERY_LAST_FAILED_AT, ReminderMetadata.iso(now));
        if (!recurring && !rearm) metadata.put(ReminderMetadata.DELIVERY_FAILED, true);

        String action;
        try {
            Map<String, Object> updates = new LinkedHashMap<>();
            updates.put("metadata", metadata);
            boolean wasSnoozed = reminder.status() == ReminderStatus.SNOOZED && reminder.snoozedUntil() != null;
            if (rearm && !wasSnoozed) updates.put("status", ReminderStatus.PENDING.name());
            ProviderCalls.block(provider.updateReminder(tenant, reminder.id(), updates), properties.providerTimeout());
            if (rearm && wasSnoozed) {
                ProviderCalls.block(provider.snooze(tenant, reminder.id(), reminder.snoozedUntil()),
                        properties.providerTimeout());
            }
            action = recurring ? "RECURRING_SKIPPED" : rearm ? "REARMED" : "GAVE_UP";
        } catch (RuntimeException e) {
            action = "REARM_FAILED";
            log.error("Reminder {}: could not record the failed delivery / re-arm it: {}", reminder.id(), e.toString(), e);
        }

        log.error("Reminder {} ('{}') was claimed but delivery failed on every channel (attempt {}/{}): {} — {}",
                reminder.id(), reminder.title(), attempt, properties.maxDeliveryAttempts(), detail,
                switch (action) {
                    case "REARMED" -> "re-armed for the next run";
                    case "GAVE_UP" -> "giving up; left SENT with delivery.failed=true";
                    case "RECURRING_SKIPPED" -> "recurring: this occurrence is lost, the series continues";
                    default -> "reminder left SENT";
                });
        record(new DeliveryFailure(reminder.id(), reminder.title(), now, attempt, detail, action));
    }

    private void record(DeliveryFailure failure) {
        synchronized (recentFailures) {
            recentFailures.addLast(failure);
            while (recentFailures.size() > MAX_RECENT_FAILURES) recentFailures.removeFirst();
        }
    }

    /** The most recent (up to 100) deliveries that failed on every channel, oldest first. */
    public List<DeliveryFailure> recentFailures() {
        synchronized (recentFailures) {
            return List.copyOf(recentFailures);
        }
    }
}
