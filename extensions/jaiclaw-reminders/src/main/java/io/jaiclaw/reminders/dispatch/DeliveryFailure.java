package io.jaiclaw.reminders.dispatch;

import java.time.Instant;

/**
 * A reminder whose delivery failed on every channel after it was claimed. Kept in a small
 * in-memory ring by {@link ReminderDispatcher#recentFailures()} (and written to the reminder's
 * metadata) so failures are never lost silently.
 *
 * @param reminderId the reminder
 * @param title      its title
 * @param at         when the delivery failed
 * @param attempt    1-based number of the failed delivery
 * @param detail     per-channel failure summary
 * @param action     what the dispatcher did: {@code REARMED}, {@code GAVE_UP}, {@code RECURRING_SKIPPED}
 *                   or {@code REARM_FAILED}
 */
public record DeliveryFailure(String reminderId, String title, Instant at, int attempt, String detail, String action) {
}
