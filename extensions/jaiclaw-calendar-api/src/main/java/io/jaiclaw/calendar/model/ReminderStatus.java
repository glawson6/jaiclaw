package io.jaiclaw.calendar.model;

/**
 * Lifecycle of a {@link Reminder}.
 *
 * <ul>
 *   <li>{@link #PENDING} waits for {@code fireAt}.</li>
 *   <li>{@link #SENT} was delivered (claimed by a delivery client).</li>
 *   <li>{@link #ACKED} was seen by the user.</li>
 *   <li>{@link #SNOOZED} waits for {@code snoozedUntil}.</li>
 *   <li>{@link #CANCELLED} will not fire.</li>
 * </ul>
 *
 * Only {@link #PENDING} and {@link #SNOOZED} reminders are "armed" (can become due).
 */
public enum ReminderStatus {
    PENDING,
    SENT,
    ACKED,
    SNOOZED,
    CANCELLED;

    /** True for the states a reminder can fire from. */
    public boolean isArmed() {
        return this == PENDING || this == SNOOZED;
    }

    public static ReminderStatus parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return ReminderStatus.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown reminder status: " + value
                    + " (expected PENDING, SENT, ACKED, SNOOZED or CANCELLED)");
        }
    }
}
