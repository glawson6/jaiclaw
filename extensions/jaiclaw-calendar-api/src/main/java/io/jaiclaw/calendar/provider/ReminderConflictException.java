package io.jaiclaw.calendar.provider;

import io.jaiclaw.calendar.model.ReminderStatus;

/**
 * The reminder is not in a state that allows the operation — most importantly, a
 * {@code markSent} claim lost the race or the reminder was already delivered. REST layers
 * map it to 409 ({@code code: CONFLICT}); MCP tools return the message as an error.
 */
public class ReminderConflictException extends RuntimeException {

    public static final String ALREADY_CLAIMED = "Reminder already claimed";

    private final String reminderId;
    private final ReminderStatus currentStatus;

    public ReminderConflictException(String reminderId, ReminderStatus currentStatus, String message) {
        super(message);
        this.reminderId = reminderId;
        this.currentStatus = currentStatus;
    }

    /** Standard "already claimed" conflict for a markSent on a non-armed reminder. */
    public static ReminderConflictException alreadyClaimed(String reminderId, ReminderStatus currentStatus) {
        return new ReminderConflictException(reminderId, currentStatus,
                ALREADY_CLAIMED + ": " + reminderId + (currentStatus != null ? " (status " + currentStatus + ")" : ""));
    }

    public String reminderId() {
        return reminderId;
    }

    public ReminderStatus currentStatus() {
        return currentStatus;
    }
}
