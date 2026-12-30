package io.jaiclaw.calendar.provider;

import io.jaiclaw.calendar.model.Reminder;
import io.jaiclaw.calendar.model.ReminderStatus;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * SPI for reminder storage. Separate from {@link CalendarProvider} so calendar backends
 * that cannot store reminders do not have to.
 *
 * <p>Providers are storage plus the reminder state machine; they do not schedule or
 * deliver anything. Event-derived values (an event-linked reminder's {@code fireAt},
 * default title) are resolved by the service layer before calling the provider.
 *
 * <p>Conventions:
 * <ul>
 *   <li>{@link #getReminder} returns an empty {@code Mono} when the reminder does not exist.</li>
 *   <li>Mutations of a missing reminder fail with {@link CalendarNotFoundException}.</li>
 *   <li>Invalid transitions fail with {@link ReminderConflictException} (markSent) or
 *       {@link IllegalArgumentException} (bad input).</li>
 *   <li>A {@code limit} of null or &lt;= 0 means "no limit".</li>
 * </ul>
 */
public interface ReminderProvider {

    /** Stores a new reminder. Generates an id when absent; sets createdAt/updatedAt. */
    Mono<Reminder> createReminder(Reminder reminder);

    Mono<Reminder> getReminder(String tenantId, String reminderId);

    /**
     * Lists reminders ordered by {@code fireAt} ascending.
     *
     * @param eventId only reminders linked to this event (nullable)
     * @param status  only reminders in this status (nullable)
     */
    Flux<Reminder> listReminders(String tenantId, String eventId, ReminderStatus status, Integer limit);

    default Flux<Reminder> listReminders(String tenantId, String eventId, ReminderStatus status) {
        return listReminders(tenantId, eventId, status, null);
    }

    /**
     * Reminders that are PENDING or SNOOZED and whose effective fire time
     * ({@code snoozedUntil}, else {@code fireAt}) is in {@code [asOf - lookback, asOf]},
     * ordered by effective fire time ascending.
     */
    Flux<Reminder> listDueReminders(String tenantId, Instant asOf, Duration lookback, Integer limit);

    default Flux<Reminder> listDueReminders(String tenantId, Instant asOf, Duration lookback) {
        return listDueReminders(tenantId, asOf, lookback, null);
    }

    /**
     * Applies field updates. Supported keys: {@code title}, {@code message}, {@code fireAt},
     * {@code offsetMinutes}, {@code channels}, {@code recurrenceRule}, {@code status}
     * (PENDING or CANCELLED only), {@code calendarId}, {@code metadata}. A new
     * {@code fireAt}/{@code offsetMinutes} re-arms the reminder (PENDING). For an
     * event-linked reminder the caller supplies the recomputed {@code fireAt} together with
     * {@code offsetMinutes}.
     */
    Mono<Reminder> updateReminder(String tenantId, String reminderId, Map<String, Object> updates);

    /**
     * Atomic delivery claim. Succeeds only from PENDING or SNOOZED; any other state, or a
     * concurrent caller that claimed first, gets {@link ReminderConflictException}. A
     * recurring reminder is re-armed at its next occurrence (PENDING, new fireAt) with
     * {@code sentAt} recorded; otherwise it becomes SENT.
     *
     * @param channels channels the client delivered to (recorded in metadata for audit)
     */
    Mono<Reminder> markSent(String tenantId, String reminderId, Instant at, List<String> channels);

    /** The user saw it: ACKED (a re-armed recurring reminder stays PENDING; only ackedAt is recorded). */
    Mono<Reminder> acknowledge(String tenantId, String reminderId, Instant at);

    /** SNOOZED until {@code until}. */
    Mono<Reminder> snooze(String tenantId, String reminderId, Instant until);

    /** Permanently deletes the reminder; {@link CalendarNotFoundException} if absent. */
    Mono<Void> deleteReminder(String tenantId, String reminderId);

    /**
     * Calendar-side hook: the linked event's start moved. Every linked reminder with an
     * {@code offsetMinutes} gets {@code fireAt = newEventStart - offset}. Armed reminders stay
     * armed (as PENDING); SENT/ACKED ones whose new fireAt is in the future are re-armed;
     * CANCELLED ones are left alone. Returns the reminders that changed.
     */
    Flux<Reminder> rescheduleForEvent(String tenantId, String eventId, Instant newEventStart);

    /**
     * Calendar-side hook: the linked event was deleted, or the task was completed. Every
     * PENDING/SNOOZED reminder of the event becomes CANCELLED. Returns the reminders that changed.
     */
    Flux<Reminder> cancelForEvent(String tenantId, String eventId);

    default String getProviderName() {
        return getClass().getSimpleName();
    }
}
