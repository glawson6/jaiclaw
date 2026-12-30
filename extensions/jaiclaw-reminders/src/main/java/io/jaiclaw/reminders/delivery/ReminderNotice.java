package io.jaiclaw.reminders.delivery;

import io.jaiclaw.calendar.model.CalendarEvent;
import io.jaiclaw.calendar.model.Reminder;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;

/**
 * Everything a {@link ReminderFormatter} needs to render one reminder message.
 *
 * @param reminder   the reminder as it was before the delivery claim
 * @param kind       which template applies
 * @param event      the linked event or task, when it could be resolved (nullable)
 * @param dueAt      event start / task due time, when known (nullable)
 * @param zone       zone for rendering times
 * @param now        the time the message is built
 * @param escalation true for the re-send of an unacknowledged reminder
 */
public record ReminderNotice(
        Reminder reminder,
        NoticeKind kind,
        CalendarEvent event,
        Instant dueAt,
        ZoneId zone,
        Instant now,
        boolean escalation
) {
    public ReminderNotice {
        Objects.requireNonNull(reminder, "reminder");
        Objects.requireNonNull(kind, "kind");
        if (zone == null) zone = ZoneId.of("UTC");
        if (now == null) now = Instant.now();
    }

    /** Short reminder id shown in messages so a reply can refer back to it. */
    public String shortId() {
        return ReminderIds.shortId(reminder.id());
    }

    public ReminderNotice asEscalation() {
        return new ReminderNotice(reminder, kind, event, dueAt, zone, now, true);
    }
}
