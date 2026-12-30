package io.jaiclaw.calendar.provider;

import io.jaiclaw.calendar.model.AppointmentRequest;
import io.jaiclaw.calendar.model.CalendarEvent;
import io.jaiclaw.calendar.model.CalendarInfo;
import io.jaiclaw.calendar.model.EventKind;
import io.jaiclaw.calendar.model.TimeSlot;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.Map;

/**
 * SPI for calendar providers.
 * Implementations provide calendar operations for different backends
 * (in-memory, Redis, Google Calendar, etc.).
 */
public interface CalendarProvider {

    Mono<CalendarEvent> createEvent(CalendarEvent event);

    Flux<CalendarEvent> listEvents(String tenantId, String calendarId, Instant startDate, Instant endDate, Integer limit);

    default Flux<CalendarEvent> listEvents(String tenantId, Instant startDate, Instant endDate, Integer limit) {
        return listEvents(tenantId, null, startDate, endDate, limit);
    }

    Mono<CalendarEvent> getEvent(String tenantId, String calendarId, String eventId);

    Mono<CalendarEvent> updateEvent(String tenantId, String calendarId, String eventId, Map<String, Object> updates);

    Mono<Void> deleteEvent(String tenantId, String calendarId, String eventId);

    Flux<TimeSlot> getAvailableSlots(Instant startDate, Instant endDate, long durationSeconds);

    Mono<CalendarEvent> scheduleAppointment(AppointmentRequest request);

    String getProviderName();

    Flux<CalendarInfo> listCalendars(String tenantId);

    Mono<CalendarInfo> createCalendar(CalendarInfo calendar);

    // --- Tasks (events of kind TASK) ---

    /**
     * Marks a task done by setting {@code completedAt}. Fails with
     * {@link CalendarNotFoundException} when the event does not exist and with
     * {@link IllegalArgumentException} when it is not a task. Completing an already
     * completed task is a no-op that returns it unchanged.
     *
     * <p>The default implementation goes through {@link #getEvent} and {@link #updateEvent}
     * (update key {@code completedAt}); providers with task indexes override or keep those
     * indexes in sync inside {@code updateEvent}. Reminder cancellation is the service
     * layer's job, not the provider's.
     */
    default Mono<CalendarEvent> completeTask(String tenantId, String calendarId, String eventId, Instant at) {
        Instant completedAt = at != null ? at : Instant.now();
        return getEvent(tenantId, calendarId, eventId)
                .switchIfEmpty(Mono.error(() -> CalendarNotFoundException.event(eventId)))
                .flatMap(event -> {
                    if (event.kind() != EventKind.TASK) {
                        return Mono.error(new IllegalArgumentException(
                                "Event " + eventId + " is not a task (kind=" + event.kind().value() + ")"));
                    }
                    if (event.completedAt() != null) {
                        return Mono.just(event);
                    }
                    return updateEvent(tenantId, calendarId, eventId, Map.of("completedAt", completedAt));
                });
    }

    /**
     * Open tasks — kind TASK, not completed, not cancelled — ordered by due time
     * ({@code startTime}) ascending.
     *
     * @param dueBefore only tasks due strictly before this instant (nullable = any)
     * @param limit     maximum results (null or &lt;= 0 = unlimited)
     */
    default Flux<CalendarEvent> listOpenTasks(String tenantId, Instant dueBefore, Integer limit) {
        Instant from = Instant.EPOCH;
        Instant to = dueBefore != null ? dueBefore : Instant.now().plus(36500, ChronoUnit.DAYS);
        Flux<CalendarEvent> tasks = listEvents(tenantId, null, from, to, null)
                .filter(CalendarEvent::isOpenTask)
                .filter(event -> dueBefore == null || event.startTime().isBefore(dueBefore))
                .sort(Comparator.comparing(CalendarEvent::startTime));
        return limit != null && limit > 0 ? tasks.take(limit) : tasks;
    }
}
