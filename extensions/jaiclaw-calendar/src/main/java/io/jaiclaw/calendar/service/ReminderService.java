package io.jaiclaw.calendar.service;

import io.jaiclaw.calendar.model.CalendarEvent;
import io.jaiclaw.calendar.model.Reminder;
import io.jaiclaw.calendar.model.ReminderOffset;
import io.jaiclaw.calendar.model.ReminderStatus;
import io.jaiclaw.calendar.provider.CalendarNotFoundException;
import io.jaiclaw.calendar.provider.CalendarProvider;
import io.jaiclaw.calendar.provider.ReminderProvider;
import io.jaiclaw.calendar.provider.ReminderTransitions;
import io.jaiclaw.calendar.recurrence.RecurrenceRule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reminder operations — the single code path used by the MCP tools, the registry tools and
 * REST delegates. Validates input against the OpenAPI contract, resolves event-linked values
 * ({@code fireAt = event.startTime - offsetMinutes}, default title) and delegates storage and
 * state transitions to the {@link ReminderProvider}.
 *
 * <p>Errors: {@link CalendarNotFoundException} (404), {@link IllegalArgumentException} (400),
 * {@link io.jaiclaw.calendar.provider.ReminderConflictException} (409, markSent only).
 */
public class ReminderService {

    private static final Logger log = LoggerFactory.getLogger(ReminderService.class);

    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 500;
    public static final int DEFAULT_LOOKBACK_MINUTES = 60;
    public static final int MAX_LOOKBACK_MINUTES = 10080;
    public static final int MAX_OFFSET_MINUTES = 43200;
    public static final int MAX_SNOOZE_MINUTES = 10080;

    private final ReminderProvider reminderProvider;
    private final CalendarProvider calendarProvider;
    private final String defaultCalendarId;
    private final Clock clock;

    public ReminderService(ReminderProvider reminderProvider, CalendarProvider calendarProvider) {
        this(reminderProvider, calendarProvider, "default", Clock.systemUTC());
    }

    public ReminderService(ReminderProvider reminderProvider, CalendarProvider calendarProvider,
                           String defaultCalendarId, Clock clock) {
        this.reminderProvider = reminderProvider;
        this.calendarProvider = calendarProvider;
        this.defaultCalendarId = defaultCalendarId != null ? defaultCalendarId : "default";
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    public ReminderProvider provider() {
        return reminderProvider;
    }

    /**
     * Creates a reminder (OpenAPI {@code createReminder}). Give {@code fireAt}, or
     * {@code eventId} + {@code offsetMinutes}. A linked reminder without either fires at the
     * event start (offset 0). Standalone reminders need a title.
     */
    public Mono<Reminder> createReminder(Reminder draft) {
        return Mono.defer(() -> {
            validateText(draft.title(), draft.message(), false);
            if (draft.offsetMinutes() != null) validateOffset(draft.offsetMinutes());
            if (draft.isRecurring()) RecurrenceRule.parse(draft.recurrenceRule());

            if (draft.isEventLinked()) {
                String calendarId = draft.calendarId() != null && !draft.calendarId().isBlank()
                        ? draft.calendarId() : defaultCalendarId;
                return requireEvent(draft.tenantId(), calendarId, draft.eventId())
                        .flatMap(event -> {
                            Integer offset = draft.offsetMinutes();
                            Instant fireAt = draft.fireAt();
                            if (offset != null || fireAt == null) {
                                offset = offset != null ? offset : 0;
                                fireAt = event.startTime().minusSeconds(offset * 60L);
                            }
                            Map<String, Object> metadata = new LinkedHashMap<>(draft.metadata());
                            if (event.timezone() != null) {
                                metadata.putIfAbsent(Reminder.META_TIMEZONE, event.timezone());
                            }
                            Reminder r = draft.toBuilder()
                                    .calendarId(calendarId)
                                    .title(isBlank(draft.title()) ? event.title() : draft.title())
                                    .offsetMinutes(offset)
                                    .fireAt(fireAt)
                                    .status(ReminderStatus.PENDING)
                                    .metadata(metadata)
                                    .build();
                            return reminderProvider.createReminder(r);
                        });
            }
            if (draft.offsetMinutes() != null) {
                throw new IllegalArgumentException("offsetMinutes requires eventId");
            }
            if (draft.fireAt() == null) {
                throw new IllegalArgumentException("Provide fireAt, or eventId (with optional offsetMinutes)");
            }
            if (isBlank(draft.title())) {
                throw new IllegalArgumentException("Standalone reminders need a title");
            }
            return reminderProvider.createReminder(draft.toBuilder().status(ReminderStatus.PENDING).build());
        }).doOnSuccess(r -> log.debug("Created reminder {} ({}) at {}", r.id(), r.title(), r.fireAt()));
    }

    /** Creates one linked reminder per offset for a freshly created event. */
    public Flux<Reminder> createForEvent(CalendarEvent event, List<ReminderOffset> offsets) {
        if (offsets == null || offsets.isEmpty()) return Flux.empty();
        return Flux.fromIterable(offsets).concatMap(offset -> createReminder(Reminder.builder()
                .tenantId(event.tenantId())
                .calendarId(event.calendarId())
                .eventId(event.id())
                .title(event.title())
                .offsetMinutes(offset.minutes())
                .channels(offset.channels())
                .build()));
    }

    /** OpenAPI {@code getReminder}; 404 when absent. */
    public Mono<Reminder> getReminder(String tenantId, String reminderId) {
        return reminderProvider.getReminder(tenantId, reminderId)
                .switchIfEmpty(Mono.error(() -> CalendarNotFoundException.reminder(reminderId)));
    }

    /** OpenAPI {@code listReminders}: ordered by fireAt ascending; limit defaults to 50 (max 500). */
    public Flux<Reminder> listReminders(String tenantId, String eventId, ReminderStatus status, Integer limit) {
        return Flux.defer(() -> reminderProvider.listReminders(tenantId, blankToNull(eventId), status, limit(limit)));
    }

    /** OpenAPI {@code listEventReminders} (REST only): 404 when the event does not exist. */
    public Flux<Reminder> listEventReminders(String tenantId, String calendarId, String eventId) {
        String cal = calendarId != null ? calendarId : defaultCalendarId;
        return requireEvent(tenantId, cal, eventId)
                .flatMapMany(event -> reminderProvider.listReminders(tenantId, eventId, null, null));
    }

    /**
     * OpenAPI {@code listDueReminders}: PENDING/SNOOZED with effective fire time in
     * {@code [asOf - lookbackMinutes, asOf]}. asOf defaults to now, lookback to 60 (1..10080).
     */
    public Flux<Reminder> listDueReminders(String tenantId, Instant asOf, Integer lookbackMinutes, Integer limit) {
        return Flux.defer(() -> {
            int lookback = lookbackMinutes != null ? lookbackMinutes : DEFAULT_LOOKBACK_MINUTES;
            if (lookback < 1 || lookback > MAX_LOOKBACK_MINUTES) {
                throw new IllegalArgumentException("lookbackMinutes must be between 1 and " + MAX_LOOKBACK_MINUTES);
            }
            Instant to = asOf != null ? asOf : clock.instant();
            return reminderProvider.listDueReminders(tenantId, to, Duration.ofMinutes(lookback), limit(limit));
        });
    }

    /**
     * OpenAPI {@code updateReminder}. Keys follow {@code ReminderUpdateRequest}: title, message,
     * fireAt, offsetMinutes, channels, recurrenceRule, status (PENDING | CANCELLED). A new
     * offsetMinutes on an event-linked reminder recomputes fireAt from the event start.
     */
    public Mono<Reminder> updateReminder(String tenantId, String reminderId, Map<String, Object> updates) {
        return Mono.defer(() -> {
            if (updates == null || updates.isEmpty()) {
                throw new IllegalArgumentException("No update fields provided");
            }
            Object title = updates.get("title");
            Object message = updates.get("message");
            validateText(title == null ? null : title.toString(), message == null ? null : message.toString(), true);
            return getReminder(tenantId, reminderId).flatMap(current -> {
                Map<String, Object> resolved = new HashMap<>(updates);
                if (updates.containsKey("offsetMinutes") && updates.get("offsetMinutes") != null) {
                    int offset = ReminderTransitions.toInt(updates.get("offsetMinutes"), "offsetMinutes");
                    validateOffset(offset);
                    if (!current.isEventLinked()) {
                        throw new IllegalArgumentException("offsetMinutes only applies to event-linked reminders");
                    }
                    String cal = current.calendarId() != null ? current.calendarId() : defaultCalendarId;
                    return requireEvent(tenantId, cal, current.eventId()).flatMap(event -> {
                        resolved.put("offsetMinutes", offset);
                        if (!updates.containsKey("fireAt")) {
                            resolved.put("fireAt", event.startTime().minusSeconds(offset * 60L));
                        }
                        return reminderProvider.updateReminder(tenantId, reminderId, resolved);
                    });
                }
                if (updates.containsKey("fireAt") && current.offsetMinutes() != null
                        && !updates.containsKey("offsetMinutes")) {
                    // An explicit time detaches the reminder from the event-relative offset.
                    resolved.put("offsetMinutes", null);
                }
                return reminderProvider.updateReminder(tenantId, reminderId, resolved);
            });
        });
    }

    /** OpenAPI {@code markReminderSent} (REST only, never an MCP tool). 409 when already claimed. */
    public Mono<Reminder> markSent(String tenantId, String reminderId, Instant sentAt, List<String> channels) {
        return reminderProvider.markSent(tenantId, reminderId, sentAt != null ? sentAt : clock.instant(),
                channels != null ? channels : List.of());
    }

    /** OpenAPI {@code acknowledgeReminder}. */
    public Mono<Reminder> acknowledge(String tenantId, String reminderId) {
        return reminderProvider.acknowledge(tenantId, reminderId, clock.instant());
    }

    /** OpenAPI {@code snoozeReminder}: exactly one of {@code minutes} (1..10080) or a future {@code until}. */
    public Mono<Reminder> snooze(String tenantId, String reminderId, Integer minutes, Instant until) {
        return Mono.defer(() -> {
            Instant now = clock.instant();
            if ((minutes == null) == (until == null)) {
                throw new IllegalArgumentException("Give exactly one of minutes or until");
            }
            Instant target;
            if (minutes != null) {
                if (minutes < 1 || minutes > MAX_SNOOZE_MINUTES) {
                    throw new IllegalArgumentException("Snooze minutes must be between 1 and " + MAX_SNOOZE_MINUTES);
                }
                target = now.plusSeconds(minutes * 60L);
            } else {
                if (!until.isAfter(now)) {
                    throw new IllegalArgumentException("Snooze until must be in the future");
                }
                target = until;
            }
            return reminderProvider.snooze(tenantId, reminderId, target);
        });
    }

    /** OpenAPI {@code deleteReminder}; 404 when absent. */
    public Mono<Void> deleteReminder(String tenantId, String reminderId) {
        return reminderProvider.deleteReminder(tenantId, reminderId);
    }

    /** Calendar-side hook: the event's start moved. */
    public Flux<Reminder> rescheduleForEvent(String tenantId, String eventId, Instant newEventStart) {
        return reminderProvider.rescheduleForEvent(tenantId, eventId, newEventStart)
                .doOnNext(r -> log.debug("Rescheduled reminder {} of event {} to {}", r.id(), eventId, r.fireAt()));
    }

    /** Calendar-side hook: the event was deleted or the task completed. */
    public Flux<Reminder> cancelForEvent(String tenantId, String eventId) {
        return reminderProvider.cancelForEvent(tenantId, eventId)
                .doOnNext(r -> log.debug("Cancelled reminder {} of event {}", r.id(), eventId));
    }

    // --- helpers ---

    private Mono<CalendarEvent> requireEvent(String tenantId, String calendarId, String eventId) {
        return calendarProvider.getEvent(tenantId, calendarId, eventId)
                .switchIfEmpty(Mono.error(() -> CalendarNotFoundException.event(eventId)));
    }

    static Integer limit(Integer limit) {
        if (limit == null) return DEFAULT_LIMIT;
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT);
        }
        return limit;
    }

    private static void validateOffset(int offset) {
        if (offset < 0 || offset > MAX_OFFSET_MINUTES) {
            throw new IllegalArgumentException("offsetMinutes must be between 0 and " + MAX_OFFSET_MINUTES);
        }
    }

    private static void validateText(String title, String message, boolean update) {
        if (title != null && title.length() > 200) {
            throw new IllegalArgumentException("title must be at most 200 characters");
        }
        if (update && title != null && title.isBlank()) {
            throw new IllegalArgumentException("title must not be blank");
        }
        if (message != null && message.length() > 2000) {
            throw new IllegalArgumentException("message must be at most 2000 characters");
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String blankToNull(String s) {
        return isBlank(s) ? null : s;
    }
}
