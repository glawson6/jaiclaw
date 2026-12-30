package io.jaiclaw.calendar.service;

import io.jaiclaw.calendar.model.AppointmentRequest;
import io.jaiclaw.calendar.model.CalendarEvent;
import io.jaiclaw.calendar.model.CalendarInfo;
import io.jaiclaw.calendar.model.Reminder;
import io.jaiclaw.calendar.model.ReminderOffset;
import io.jaiclaw.calendar.model.TimeSlot;
import io.jaiclaw.calendar.provider.CalendarNotFoundException;
import io.jaiclaw.calendar.provider.CalendarProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Service layer for calendar operations.
 * Provides a facade over the calendar provider and, when a {@link ReminderService} is
 * attached, keeps event-linked reminders in sync: moving an event re-schedules its offset
 * reminders, deleting an event or completing a task cancels its pending reminders.
 */
public class CalendarService {

    private static final Logger log = LoggerFactory.getLogger(CalendarService.class);

    private final CalendarProvider calendarProvider;
    private final ReminderService reminderService;

    public CalendarService(CalendarProvider calendarProvider) {
        this(calendarProvider, null);
    }

    /**
     * @param reminderService nullable; without it no reminder sync happens and
     *                        {@link #createEvent(CalendarEvent, List)} ignores offsets
     */
    public CalendarService(CalendarProvider calendarProvider, ReminderService reminderService) {
        this.calendarProvider = calendarProvider;
        this.reminderService = reminderService;
    }

    /** The attached reminder service, or null. */
    public ReminderService reminderService() {
        return reminderService;
    }

    public Mono<CalendarEvent> createEvent(CalendarEvent event) {
        log.debug("Creating event: {}", event.title());
        return calendarProvider.createEvent(event);
    }

    /** Creates the event, then one linked reminder per offset. */
    public Mono<EventWithReminders> createEvent(CalendarEvent event, List<ReminderOffset> reminders) {
        return createEvent(event).flatMap(created -> {
            if (reminderService == null || reminders == null || reminders.isEmpty()) {
                return Mono.just(new EventWithReminders(created, List.of()));
            }
            return reminderService.createForEvent(created, reminders).collectList()
                    .map(list -> new EventWithReminders(created, list));
        });
    }

    /** An event plus the reminders created with it. */
    public record EventWithReminders(CalendarEvent event, List<Reminder> reminders) {}

    public Flux<CalendarEvent> listEvents(String tenantId, String calendarId, Instant startDate, Instant endDate, Integer limit) {
        log.debug("Listing events for tenant: {}, calendar: {} from {} to {}", tenantId, calendarId, startDate, endDate);
        return calendarProvider.listEvents(tenantId, calendarId, startDate, endDate, limit);
    }

    public Mono<CalendarEvent> getEvent(String tenantId, String calendarId, String eventId) {
        log.debug("Getting event: {} for tenant: {}, calendar: {}", eventId, tenantId, calendarId);
        return calendarProvider.getEvent(tenantId, calendarId, eventId);
    }

    /** Updates the event; when its start moved, re-schedules its offset reminders. */
    public Mono<CalendarEvent> updateEvent(String tenantId, String calendarId, String eventId, Map<String, Object> updates) {
        log.debug("Updating event: {} for tenant: {}, calendar: {}", eventId, tenantId, calendarId);
        if (reminderService == null) {
            return calendarProvider.updateEvent(tenantId, calendarId, eventId, updates);
        }
        return calendarProvider.getEvent(tenantId, calendarId, eventId)
                .map(CalendarEvent::startTime)
                .defaultIfEmpty(Instant.EPOCH)
                .flatMap(oldStart -> calendarProvider.updateEvent(tenantId, calendarId, eventId, updates)
                        .flatMap(updated -> updated.startTime() != null && !updated.startTime().equals(oldStart)
                                ? reminderService.rescheduleForEvent(tenantId, eventId, updated.startTime())
                                        .then(Mono.just(updated))
                                : Mono.just(updated)));
    }

    /** Deletes the event and cancels its pending reminders. */
    public Mono<Void> deleteEvent(String tenantId, String calendarId, String eventId) {
        log.debug("Deleting event: {} for tenant: {}, calendar: {}", eventId, tenantId, calendarId);
        Mono<Void> delete = calendarProvider.deleteEvent(tenantId, calendarId, eventId);
        if (reminderService == null) {
            return delete;
        }
        return delete.then(reminderService.cancelForEvent(tenantId, eventId).then());
    }

    /** Event lookup that fails with {@link CalendarNotFoundException} instead of completing empty. */
    public Mono<CalendarEvent> requireEvent(String tenantId, String calendarId, String eventId) {
        return calendarProvider.getEvent(tenantId, calendarId, eventId)
                .switchIfEmpty(Mono.error(() -> CalendarNotFoundException.event(eventId)));
    }

    // --- Tasks ---

    /**
     * OpenAPI {@code completeTask}: sets completedAt on a task and cancels its pending
     * reminders. {@link IllegalArgumentException} for a plain event, 404 when absent.
     */
    public Mono<CalendarEvent> completeTask(String tenantId, String calendarId, String eventId, Instant at) {
        log.debug("Completing task: {} for tenant: {}, calendar: {}", eventId, tenantId, calendarId);
        Mono<CalendarEvent> completed = calendarProvider.completeTask(tenantId, calendarId, eventId,
                at != null ? at : Instant.now());
        if (reminderService == null) {
            return completed;
        }
        return completed.flatMap(task -> reminderService.cancelForEvent(tenantId, eventId).then(Mono.just(task)));
    }

    /** OpenAPI {@code listOpenTasks}: open tasks ordered by due time; limit defaults to 50 (max 500). */
    public Flux<CalendarEvent> listOpenTasks(String tenantId, Instant dueBefore, Integer limit) {
        return Flux.defer(() -> calendarProvider.listOpenTasks(tenantId, dueBefore, ReminderService.limit(limit)));
    }

    public Flux<TimeSlot> getAvailableSlots(Instant startDate, Instant endDate, long durationSeconds) {
        log.debug("Finding available slots from {} to {} for {} seconds", startDate, endDate, durationSeconds);
        return calendarProvider.getAvailableSlots(startDate, endDate, durationSeconds);
    }

    public Mono<CalendarEvent> scheduleAppointment(AppointmentRequest request) {
        log.debug("Scheduling appointment: {}", request.title());
        return calendarProvider.scheduleAppointment(request);
    }

    public String getProviderName() {
        return calendarProvider.getProviderName();
    }

    public Flux<CalendarInfo> listCalendars(String tenantId) {
        log.debug("Listing calendars for tenant: {}", tenantId);
        return calendarProvider.listCalendars(tenantId);
    }

    public Mono<CalendarInfo> createCalendar(CalendarInfo calendar) {
        log.debug("Creating calendar: {} for tenant: {}", calendar.id(), calendar.tenantId());
        return calendarProvider.createCalendar(calendar);
    }
}
