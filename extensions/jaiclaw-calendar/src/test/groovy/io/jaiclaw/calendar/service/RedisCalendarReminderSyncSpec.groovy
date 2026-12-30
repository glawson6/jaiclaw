package io.jaiclaw.calendar.service

import io.jaiclaw.calendar.config.CalendarProperties
import io.jaiclaw.calendar.model.EventKind
import io.jaiclaw.calendar.model.Reminder
import io.jaiclaw.calendar.provider.CalendarProvider
import io.jaiclaw.calendar.provider.RedisCalendarProvider
import io.jaiclaw.calendar.provider.RedisReminderProvider
import io.jaiclaw.calendar.provider.RedisTestSupport
import io.jaiclaw.calendar.provider.ReminderProvider
import io.jaiclaw.calendar.tool.CalendarTools
import io.jaiclaw.calendar.util.CalendarEventValidator
import spock.lang.Requires

import java.time.Duration

@Requires({ RedisTestSupport.dockerAvailable() })
class RedisCalendarReminderSyncSpec extends CalendarReminderSyncContractSpec {

    @Override
    CalendarProvider calendarProvider() {
        RedisTestSupport.flush()
        new RedisCalendarProvider(RedisTestSupport.template(), CalendarTools.createObjectMapper(),
                new CalendarEventValidator(CalendarProperties.defaults()))
    }

    @Override
    ReminderProvider reminderProvider() {
        new RedisReminderProvider(RedisTestSupport.template(), CalendarTools.createObjectMapper())
    }

    def "event move re-scores the due ZSET; task completion clears tasks:open"() {
        given:
        def redis = RedisTestSupport.template()
        def task = event(kind: EventKind.TASK)
        def r = reminderService.createReminder(Reminder.builder().tenantId(T).eventId(task.id()).offsetMinutes(10).build()).block()
        def dueKey = "tenant:${T}:reminders:due".toString()
        def openKey = "tenant:${T}:tasks:open".toString()
        def newStart = start.plus(Duration.ofHours(1))

        expect:
        redis.opsForZSet().score(openKey, "${CAL}:${task.id()}".toString()).block() == (double) start.epochSecond

        when:
        calendarService.updateEvent(T, CAL, task.id(), [startTime: newStart.toString(),
                                                     endTime: newStart.plus(Duration.ofHours(1)).toString()]).block()

        then:
        redis.opsForZSet().score(dueKey, r.id()).block() == (double) newStart.minus(Duration.ofMinutes(10)).epochSecond
        redis.opsForZSet().score(openKey, "${CAL}:${task.id()}".toString()).block() == (double) newStart.epochSecond

        when:
        calendarService.completeTask(T, CAL, task.id(), null).block()

        then:
        redis.opsForZSet().score(openKey, "${CAL}:${task.id()}".toString()).block() == null
        redis.opsForZSet().score(dueKey, r.id()).block() == null
    }
}
