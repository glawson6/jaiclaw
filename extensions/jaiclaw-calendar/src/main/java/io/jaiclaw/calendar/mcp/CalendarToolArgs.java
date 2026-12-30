package io.jaiclaw.calendar.mcp;

import io.jaiclaw.calendar.config.CalendarProperties;
import io.jaiclaw.calendar.model.Attendee;
import io.jaiclaw.calendar.model.CalendarEvent;
import io.jaiclaw.calendar.model.EventKind;
import io.jaiclaw.calendar.model.ReminderOffset;
import io.jaiclaw.calendar.model.TimeSlot;
import io.jaiclaw.calendar.provider.CalendarEventUpdates;
import io.jaiclaw.calendar.provider.ReminderTransitions;
import io.jaiclaw.calendar.service.CalendarService;
import io.jaiclaw.calendar.util.CalendarEventValidator;
import io.jaiclaw.calendar.util.DateParsingUtil;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Argument parsing and the shared {@code create_event} flow used by both the MCP tools
 * ({@link CalendarMcpToolProvider}) and the registry tool {@code calendar_create_event}, so
 * the two surfaces accept the same arguments and behave identically.
 */
public final class CalendarToolArgs {

    static final long TIMEOUT_SECONDS = 30;

    private CalendarToolArgs() {}

    // --- scalar helpers ---

    public static String requireString(Map<String, Object> args, String key) {
        Object value = args.get(key);
        if (value == null || value.toString().isBlank()) {
            throw new IllegalArgumentException("Missing required parameter: " + key);
        }
        return value.toString();
    }

    public static String optString(Map<String, Object> args, String key) {
        Object value = args.get(key);
        return value == null || value.toString().isBlank() ? null : value.toString();
    }

    public static String stringOrDefault(Map<String, Object> args, String key, String defaultValue) {
        String v = optString(args, key);
        return v != null ? v : defaultValue;
    }

    public static Integer optInt(Map<String, Object> args, String key) {
        Object value = args.get(key);
        if (value == null || value.toString().isBlank()) return null;
        if (value instanceof Number n) {
            if (n.doubleValue() != Math.rint(n.doubleValue())) {
                throw new IllegalArgumentException(key + " must be an integer, got " + value);
            }
            return n.intValue();
        }
        return ReminderTransitions.toInt(value, key);
    }

    public static Boolean optBoolean(Map<String, Object> args, String key) {
        Object value = args.get(key);
        if (value == null || value.toString().isBlank()) return null;
        if (value instanceof Boolean b) return b;
        return Boolean.parseBoolean(value.toString().trim());
    }

    public static Instant optInstant(Map<String, Object> args, String key) {
        Object value = args.get(key);
        if (value == null || value.toString().isBlank()) return null;
        return ReminderTransitions.toInstant(value, key);
    }

    public static List<String> optStringList(Map<String, Object> args, String key) {
        Object value = args.get(key);
        return value == null ? null : ReminderTransitions.toStringList(value);
    }

    /**
     * {@code reminders} argument: a list of {@code {type, minutes}} objects (OpenAPI
     * {@code ReminderOffset}); bare integers are accepted as minutes on the default channels.
     */
    public static List<ReminderOffset> optReminderOffsets(Map<String, Object> args, String key) {
        Object value = args.get(key);
        if (value == null) return List.of();
        if (!(value instanceof Collection<?> items)) {
            throw new IllegalArgumentException(key + " must be an array of {type, minutes}");
        }
        List<ReminderOffset> out = new ArrayList<>();
        for (Object item : items) {
            if (item instanceof Number n) {
                out.add(new ReminderOffset(ReminderOffset.DEFAULT_CHANNEL_TYPE, n.intValue()));
            } else if (item instanceof Map<?, ?> m) {
                Object minutes = m.get("minutes");
                if (minutes == null) {
                    throw new IllegalArgumentException(key + " entries need minutes");
                }
                Object type = m.get("type");
                out.add(new ReminderOffset(type == null ? ReminderOffset.DEFAULT_CHANNEL_TYPE : type.toString(),
                        ReminderTransitions.toInt(minutes, "minutes")));
            } else if (item != null) {
                out.add(new ReminderOffset(ReminderOffset.DEFAULT_CHANNEL_TYPE,
                        ReminderTransitions.toInt(item, "minutes")));
            }
        }
        return out;
    }

    public static List<Attendee> optAttendees(Map<String, Object> args, String key) {
        Object value = args.get(key);
        return value == null ? null : CalendarEventUpdates.toAttendees(value);
    }

    // --- shared create_event flow ---

    /**
     * Creates an event (explicit or auto-scheduled) with optional kind, attendees, allDay,
     * recurrenceRule and reminders. Returns the tool payload
     * {@code {success, mode, event, reminders?}}. Validation failures throw
     * {@link IllegalArgumentException}.
     */
    public static Map<String, Object> createEvent(CalendarService calendarService, CalendarEventValidator validator,
                                                  CalendarProperties properties, String tenantId,
                                                  Map<String, Object> args) throws Exception {
        String title = requireString(args, "title");
        String calendarId = stringOrDefault(args, "calendarId", properties.defaultCalendarName());
        EventKind kind = EventKind.fromValue(optString(args, "kind"));
        boolean allDay = Boolean.TRUE.equals(optBoolean(args, "allDay"));
        Instant start = optInstant(args, "startTime");
        Instant end = optInstant(args, "endTime");
        Integer durationMinutes = optInt(args, "durationMinutes");
        List<ReminderOffset> offsets = optReminderOffsets(args, "reminders");
        List<Attendee> attendees = optAttendees(args, "attendees");

        String mode;
        if (start != null) {
            mode = "explicit";
            if (end == null) {
                if (durationMinutes != null && durationMinutes > 0) {
                    end = start.plus(durationMinutes, ChronoUnit.MINUTES);
                } else if (allDay) {
                    end = start.plus(1, ChronoUnit.DAYS);
                } else if (kind == EventKind.TASK) {
                    // A task only has a due time; give it the minimum slot so it validates.
                    end = start.plus(properties.minimumEventDurationMinutes(), ChronoUnit.MINUTES);
                } else {
                    throw new IllegalArgumentException(
                            "Provide startTime+endTime, startTime+durationMinutes, or durationMinutes (auto-schedule)");
                }
            }
        } else if (durationMinutes != null && durationMinutes > 0) {
            mode = "auto-schedule";
            long durationSeconds = durationMinutes * 60L;
            String earliestArg = optString(args, "earliestTime");
            String latestArg = optString(args, "latestTime");
            Instant earliest = earliestArg != null ? DateParsingUtil.parseStartDate(earliestArg) : Instant.now();
            Instant latest = latestArg != null ? DateParsingUtil.parseEndDate(latestArg) : earliest.plus(Duration.ofDays(30));
            Optional<TimeSlot> slot = Optional.ofNullable(await(
                    calendarService.getAvailableSlots(earliest, latest, durationSeconds).next()));
            if (slot.isEmpty()) {
                throw new IllegalArgumentException("No available slots found for the appointment");
            }
            start = slot.get().startTime();
            end = start.plusSeconds(durationSeconds);
        } else {
            throw new IllegalArgumentException(
                    "Provide startTime+endTime, startTime+durationMinutes, or durationMinutes (auto-schedule)");
        }

        Optional<String> error = validator.validateEventTiming(start, end);
        if (error.isPresent()) {
            throw new IllegalArgumentException(error.get());
        }

        CalendarEvent.Builder builder = CalendarEvent.builder()
                .tenantId(tenantId).calendarId(calendarId).title(title)
                .email(optString(args, "email")).organizer(optString(args, "organizer"))
                .description(stringOrDefault(args, "description", ""))
                .location(stringOrDefault(args, "location", ""))
                .startTime(start).endTime(end)
                .allDay(allDay).kind(kind)
                .recurrenceRule(optString(args, "recurrenceRule"));
        if (attendees != null) builder.attendees(attendees);

        CalendarService.EventWithReminders created = await(calendarService.createEvent(builder.build(), offsets));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("mode", mode);
        result.put("event", created.event());
        if (!created.reminders().isEmpty()) {
            result.put("reminders", created.reminders());
        }
        return result;
    }

    /** Waits for a publisher, re-throwing the original error rather than an ExecutionException. */
    public static <T> T await(reactor.core.publisher.Mono<T> mono) throws Exception {
        try {
            return mono.toFuture().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception ex) throw ex;
            if (cause instanceof Error err) throw err;
            throw e;
        }
    }
}
