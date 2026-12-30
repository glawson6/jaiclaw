package io.jaiclaw.reminders.delivery;

/** What a reminder message is about; picks the template. */
public enum NoticeKind {
    /** Reminder of a calendar event (meeting, appointment). */
    EVENT,
    /** A task is coming due (or due now). */
    TASK_DUE,
    /** A task's due time has already passed. */
    TASK_OVERDUE,
    /** Standalone reminder with no linked event. */
    REMINDER
}
