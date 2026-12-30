package io.jaiclaw.calendar.provider;

import io.jaiclaw.calendar.model.Attendee;
import io.jaiclaw.calendar.model.CalendarEvent;
import io.jaiclaw.calendar.model.EventKind;
import io.jaiclaw.calendar.model.EventStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Applies an update map to a {@link CalendarEvent}. Shared by the in-memory and Redis
 * providers so both accept the same keys: {@code title}, {@code email}, {@code description},
 * {@code startTime}, {@code endTime}, {@code location}, {@code status}, {@code allDay},
 * {@code organizer}, {@code recurrenceRule}, {@code attendees}, {@code kind},
 * {@code completedAt}. Unknown keys are logged and ignored (pre-existing behaviour).
 */
public final class CalendarEventUpdates {

    private static final Logger log = LoggerFactory.getLogger(CalendarEventUpdates.class);

    private CalendarEventUpdates() {}

    public static CalendarEvent apply(CalendarEvent event, Map<String, Object> updates, Instant now) {
        CalendarEvent.Builder builder = event.toBuilder().updatedAt(now);
        updates.forEach((key, value) -> {
            switch (key) {
                case "title" -> builder.title((String) value);
                case "email" -> builder.email((String) value);
                case "description" -> builder.description((String) value);
                case "startTime" -> builder.startTime(ReminderTransitions.toInstant(value, "startTime"));
                case "endTime" -> builder.endTime(ReminderTransitions.toInstant(value, "endTime"));
                case "location" -> builder.location((String) value);
                case "status" -> builder.status(value instanceof EventStatus s ? s
                        : EventStatus.valueOf(value.toString().trim().toUpperCase()));
                case "allDay" -> builder.allDay(value instanceof Boolean b ? b : Boolean.parseBoolean(value.toString()));
                case "organizer" -> builder.organizer((String) value);
                case "recurrenceRule" -> builder.recurrenceRule(value == null || value.toString().isBlank()
                        ? null : value.toString());
                case "attendees" -> builder.attendees(toAttendees(value));
                case "kind" -> {
                    EventKind kind = value instanceof EventKind k ? k : EventKind.fromValue(String.valueOf(value));
                    builder.kind(kind);
                    if (kind == EventKind.EVENT) {
                        builder.completedAt(null); // completedAt is always null for plain events
                    }
                }
                case "completedAt" -> builder.completedAt(value == null ? null
                        : ReminderTransitions.toInstant(value, "completedAt"));
                default -> log.warn("Unknown update field: {}", key);
            }
        });
        return builder.build();
    }

    /** Accepts a list of {@link Attendee}, of e-mail strings, or a comma-separated string. */
    public static List<Attendee> toAttendees(Object value) {
        if (value == null) return List.of();
        List<Attendee> out = new ArrayList<>();
        if (value instanceof Collection<?> c) {
            for (Object o : c) {
                if (o instanceof Attendee a) {
                    out.add(a);
                } else if (o instanceof Map<?, ?> m) {
                    Object email = m.get("email");
                    Object name = m.get("name");
                    if (email != null) {
                        out.add(new Attendee(name != null ? name.toString() : email.toString(), email.toString()));
                    }
                } else if (o != null && !o.toString().isBlank()) {
                    out.add(new Attendee(o.toString().trim(), o.toString().trim()));
                }
            }
            return out;
        }
        for (String s : value.toString().split(",")) {
            if (!s.isBlank()) out.add(new Attendee(s.trim(), s.trim()));
        }
        return out;
    }
}
