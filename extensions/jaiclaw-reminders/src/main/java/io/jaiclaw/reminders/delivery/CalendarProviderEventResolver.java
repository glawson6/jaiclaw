package io.jaiclaw.reminders.delivery;

import io.jaiclaw.calendar.model.CalendarEvent;
import io.jaiclaw.calendar.model.Reminder;
import io.jaiclaw.calendar.provider.CalendarProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Optional;

/** {@link ReminderEventResolver} backed by a (local or remote) {@link CalendarProvider}. */
public class CalendarProviderEventResolver implements ReminderEventResolver {

    private static final Logger log = LoggerFactory.getLogger(CalendarProviderEventResolver.class);

    private final CalendarProvider calendarProvider;
    private final Duration timeout;

    public CalendarProviderEventResolver(CalendarProvider calendarProvider, Duration timeout) {
        this.calendarProvider = calendarProvider;
        this.timeout = timeout != null ? timeout : Duration.ofSeconds(30);
    }

    @Override
    public Optional<CalendarEvent> resolve(Reminder reminder) {
        if (!reminder.isEventLinked()) return Optional.empty();
        try {
            return Optional.ofNullable(calendarProvider
                    .getEvent(reminder.tenantId(), reminder.calendarId(), reminder.eventId())
                    .block(timeout));
        } catch (RuntimeException e) {
            log.debug("Event {} of reminder {} could not be loaded: {}", reminder.eventId(), reminder.id(), e.toString());
            return Optional.empty();
        }
    }
}
