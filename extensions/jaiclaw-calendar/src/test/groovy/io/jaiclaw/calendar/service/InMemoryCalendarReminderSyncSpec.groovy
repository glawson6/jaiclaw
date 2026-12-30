package io.jaiclaw.calendar.service

import io.jaiclaw.calendar.provider.CalendarProvider
import io.jaiclaw.calendar.provider.InMemoryCalendarProvider
import io.jaiclaw.calendar.provider.InMemoryReminderProvider
import io.jaiclaw.calendar.provider.ReminderProvider

class InMemoryCalendarReminderSyncSpec extends CalendarReminderSyncContractSpec {
    @Override
    CalendarProvider calendarProvider() { new InMemoryCalendarProvider() }

    @Override
    ReminderProvider reminderProvider() { new InMemoryReminderProvider() }
}
