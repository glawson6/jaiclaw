package io.jaiclaw.calendar.service

import io.jaiclaw.calendar.model.CalendarEvent
import io.jaiclaw.calendar.model.EventKind
import io.jaiclaw.calendar.model.Reminder
import io.jaiclaw.calendar.model.ReminderOffset
import io.jaiclaw.calendar.model.ReminderStatus
import io.jaiclaw.calendar.provider.CalendarNotFoundException
import io.jaiclaw.calendar.provider.CalendarProvider
import io.jaiclaw.calendar.provider.ReminderProvider
import spock.lang.Specification

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Event ↔ reminder synchronisation and tasks through the service layer (the single code
 * path used by MCP tools and REST delegates). Run against in-memory and Redis providers.
 */
abstract class CalendarReminderSyncContractSpec extends Specification {

    static final String T = 'tenant-a'
    static final String CAL = 'default'

    abstract CalendarProvider calendarProvider()
    abstract ReminderProvider reminderProvider()

    CalendarService calendarService
    ReminderService reminderService
    Instant start

    def setup() {
        def cp = calendarProvider()
        reminderService = new ReminderService(reminderProvider(), cp, CAL, Clock.systemUTC())
        calendarService = new CalendarService(cp, reminderService)
        start = Instant.now().plus(Duration.ofDays(2)).truncatedTo(ChronoUnit.SECONDS)
    }

    CalendarEvent event(Map fields = [:]) {
        def b = CalendarEvent.builder().tenantId(T).calendarId(CAL).title('Dentist')
                .startTime(start).endTime(start.plus(Duration.ofHours(1)))
        fields.each { k, v -> b."$k"(v) }
        calendarService.createEvent(b.build()).block()
    }

    List<Reminder> remindersOf(String eventId) {
        reminderService.listReminders(T, eventId, null, null).collectList().block()
    }

    def "creating an event with offsets creates linked reminders at start - offset"() {
        when:
        def created = calendarService.createEvent(CalendarEvent.builder().tenantId(T).calendarId(CAL).title('Dentist')
                .startTime(start).endTime(start.plus(Duration.ofHours(1))).build(),
                [new ReminderOffset('telegram', 60), new ReminderOffset('notification', 15)]).block()

        then:
        created.reminders().size() == 2
        def byOffset = created.reminders().collectEntries { [(it.offsetMinutes()): it] }
        byOffset[60].fireAt() == start.minus(Duration.ofMinutes(60))
        byOffset[60].channels() == ['telegram']
        byOffset[15].channels() == []
        created.reminders().every { it.title() == 'Dentist' && it.eventId() == created.event().id() && it.calendarId() == CAL }
    }

    def "moving an event re-scores its offset reminders"() {
        given:
        def e = event()
        def r = reminderService.createReminder(Reminder.builder().tenantId(T).eventId(e.id()).offsetMinutes(30).build()).block()
        def newStart = start.plus(Duration.ofHours(5))

        when:
        calendarService.updateEvent(T, CAL, e.id(), [startTime: newStart.toString(),
                                                   endTime: newStart.plus(Duration.ofHours(1)).toString()]).block()

        then:
        def moved = reminderService.getReminder(T, r.id()).block()
        moved.fireAt() == newStart.minus(Duration.ofMinutes(30))
        moved.status() == ReminderStatus.PENDING
        reminderService.listDueReminders(T, newStart.minus(Duration.ofMinutes(30)), 1, null).collectList().block()*.id() == [r.id()]
        reminderService.listDueReminders(T, start.minus(Duration.ofMinutes(30)), 1, null).collectList().block().isEmpty()
    }

    def "an update that does not move the start leaves reminders alone"() {
        given:
        def e = event()
        def r = reminderService.createReminder(Reminder.builder().tenantId(T).eventId(e.id()).offsetMinutes(10).build()).block()

        when:
        calendarService.updateEvent(T, CAL, e.id(), [title: 'Dentist (moved room)']).block()

        then:
        reminderService.getReminder(T, r.id()).block().updatedAt() == r.updatedAt()
    }

    def "deleting an event cancels its pending reminders"() {
        given:
        def e = event()
        def r = reminderService.createReminder(Reminder.builder().tenantId(T).eventId(e.id()).offsetMinutes(10).build()).block()

        when:
        calendarService.deleteEvent(T, CAL, e.id()).block()

        then:
        reminderService.getReminder(T, r.id()).block().status() == ReminderStatus.CANCELLED
        reminderService.listDueReminders(T, r.fireAt(), 5, null).collectList().block().isEmpty()
    }

    def "completeTask sets completedAt, cancels pending reminders and drops it from open tasks"() {
        given:
        def task = event(kind: EventKind.TASK, title: 'Call Bob')
        def r = reminderService.createReminder(Reminder.builder().tenantId(T).eventId(task.id()).offsetMinutes(5).build()).block()
        def at = Instant.now().truncatedTo(ChronoUnit.SECONDS)

        expect:
        calendarService.listOpenTasks(T, null, null).collectList().block()*.id() == [task.id()]

        when:
        def done = calendarService.completeTask(T, CAL, task.id(), at).block()

        then:
        done.completedAt() == at
        done.kind() == EventKind.TASK
        reminderService.getReminder(T, r.id()).block().status() == ReminderStatus.CANCELLED
        calendarService.listOpenTasks(T, null, null).collectList().block().isEmpty()

        and: 'completing again is a no-op'
        calendarService.completeTask(T, CAL, task.id(), at.plusSeconds(60)).block().completedAt() == at
    }

    def "completeTask rejects a plain event and an unknown id"() {
        given:
        def e = event()

        when:
        calendarService.completeTask(T, CAL, e.id(), null).block()

        then:
        def ex = thrown(IllegalArgumentException)
        ex.message.contains('is not a task')

        when:
        calendarService.completeTask(T, CAL, 'nope', null).block()

        then:
        def nf = thrown(CalendarNotFoundException)
        nf.message == 'Event not found: nope'
    }

    def "listOpenTasks: tasks only, ordered by due time, dueBefore and limit"() {
        given:
        def later = event(kind: EventKind.TASK, title: 'later', startTime: start.plus(Duration.ofDays(3)),
                endTime: start.plus(Duration.ofDays(3)).plus(Duration.ofHours(1)))
        def soon = event(kind: EventKind.TASK, title: 'soon')
        event(title: 'meeting')

        expect:
        calendarService.listOpenTasks(T, null, null).collectList().block()*.id() == [soon.id(), later.id()]
        calendarService.listOpenTasks(T, start.plus(Duration.ofDays(1)), null).collectList().block()*.id() == [soon.id()]
        calendarService.listOpenTasks(T, null, 1).collectList().block()*.id() == [soon.id()]
        calendarService.listOpenTasks('tenant-b', null, null).collectList().block().isEmpty()
    }

    def "changing a task back to an event removes it from open tasks"() {
        given:
        def task = event(kind: EventKind.TASK)

        when:
        calendarService.updateEvent(T, CAL, task.id(), [kind: 'event']).block()

        then:
        calendarService.listOpenTasks(T, null, null).collectList().block().isEmpty()
    }

    def "createReminder: linked without offset fires at the start; offset recomputed on update"() {
        given:
        def e = event()

        when:
        def r = reminderService.createReminder(Reminder.builder().tenantId(T).eventId(e.id()).build()).block()

        then:
        r.fireAt() == start
        r.offsetMinutes() == 0
        r.title() == 'Dentist'

        when:
        def updated = reminderService.updateReminder(T, r.id(), [offsetMinutes: 45]).block()

        then:
        updated.fireAt() == start.minus(Duration.ofMinutes(45))
        updated.offsetMinutes() == 45
    }

    def "createReminder validation"() {
        when:
        reminderService.createReminder(Reminder.builder().tenantId(T).fireAt(start).build()).block()
        then:
        thrown(IllegalArgumentException) // standalone needs a title

        when:
        reminderService.createReminder(Reminder.builder().tenantId(T).title('x').offsetMinutes(5).build()).block()
        then:
        thrown(IllegalArgumentException) // offset needs an event

        when:
        reminderService.createReminder(Reminder.builder().tenantId(T).eventId('missing').offsetMinutes(5).build()).block()
        then:
        thrown(CalendarNotFoundException)

        when:
        reminderService.createReminder(Reminder.builder().tenantId(T).title('x').fireAt(start).recurrenceRule('FREQ=HOURLY').build()).block()
        then:
        thrown(IllegalArgumentException)
    }

    def "snooze needs exactly one of minutes or a future until"() {
        given:
        def r = reminderService.createReminder(Reminder.builder().tenantId(T).title('x').fireAt(start).build()).block()

        when:
        def snoozed = reminderService.snooze(T, r.id(), 30, null).block()

        then:
        snoozed.status() == ReminderStatus.SNOOZED
        (28..30).contains(Duration.between(Instant.now(), snoozed.snoozedUntil()).toMinutes() as int)

        when:
        reminderService.snooze(T, r.id(), 30, start).block()
        then:
        thrown(IllegalArgumentException)

        when:
        reminderService.snooze(T, r.id(), null, Instant.now().minusSeconds(5)).block()
        then:
        thrown(IllegalArgumentException)
    }

    def "markSent goes through the service; listEventReminders 404s for an unknown event"() {
        given:
        def e = event()
        def r = reminderService.createReminder(Reminder.builder().tenantId(T).eventId(e.id()).offsetMinutes(0).build()).block()

        expect:
        reminderService.markSent(T, r.id(), null, ['telegram']).block().status() == ReminderStatus.SENT
        reminderService.listEventReminders(T, CAL, e.id()).collectList().block()*.id() == [r.id()]

        when:
        reminderService.listEventReminders(T, CAL, 'missing').collectList().block()

        then:
        thrown(CalendarNotFoundException)
    }
}
