package io.jaiclaw.reminders.delivery;

import io.jaiclaw.calendar.model.CalendarEvent;
import io.jaiclaw.calendar.model.Reminder;

import java.util.Optional;

/**
 * Looks up the event or task a reminder is linked to, so messages can say "task due" vs
 * "meeting at" and the dispatcher can skip completed tasks. The auto-configuration backs it with a
 * {@code CalendarProvider} bean when one exists; otherwise {@link #NONE} is used and messages fall
 * back to the reminder's own fields.
 */
@FunctionalInterface
public interface ReminderEventResolver {

    ReminderEventResolver NONE = reminder -> Optional.empty();

    /** Never throws; returns empty when the reminder is standalone or the lookup fails. */
    Optional<CalendarEvent> resolve(Reminder reminder);
}
