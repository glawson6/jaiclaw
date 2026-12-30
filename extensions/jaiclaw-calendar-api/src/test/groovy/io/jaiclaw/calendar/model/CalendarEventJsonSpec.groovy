package io.jaiclaw.calendar.model

import spock.lang.Specification
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper

import java.time.Instant

class CalendarEventJsonSpec extends Specification {

    def mapper = JsonMapper.builder().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build()

    def "JSON stored before kind/completedAt existed deserializes as a plain event"() {
        given:
        def legacy = '''{"id":"e1","tenantId":"t1","calendarId":"default","title":"Old","startTime":"2026-01-01T10:00:00Z",
            "endTime":"2026-01-01T11:00:00Z","status":"CONFIRMED","allDay":false,"attendees":[],"metadata":{},
            "createdAt":"2025-12-01T00:00:00Z","updatedAt":"2025-12-01T00:00:00Z","durationInSeconds":3600}'''

        when:
        def event = mapper.readValue(legacy, CalendarEvent)

        then:
        event.kind() == EventKind.EVENT
        event.completedAt() == null
        event.title() == 'Old'
        !event.isTask()
    }

    def "kind serializes lower-case and round-trips"() {
        given:
        def task = CalendarEvent.builder().id('t1').title('Call Bob').kind(EventKind.TASK)
                .startTime(Instant.parse('2026-01-01T10:00:00Z')).endTime(Instant.parse('2026-01-01T10:30:00Z'))
                .completedAt(Instant.parse('2026-01-01T10:05:00Z')).build()

        when:
        def json = mapper.writeValueAsString(task)
        def back = mapper.readValue(json, CalendarEvent)

        then:
        json.contains('"kind":"task"')
        !json.contains('"task":')    // isTask() is not serialized
        back == task
    }

    def "kind parses case-insensitively and null/blank means event"() {
        expect:
        EventKind.fromValue(v) == expected

        where:
        v      || expected
        'task' || EventKind.TASK
        'TASK' || EventKind.TASK
        'event'|| EventKind.EVENT
        null   || EventKind.EVENT
        ''     || EventKind.EVENT
    }

    def "pre-1.5.0 18-argument constructor still works"() {
        when:
        def e = new CalendarEvent('id', 't', 'c', 'e@x', 'T', 'd', 'UTC', Instant.EPOCH, Instant.EPOCH.plusSeconds(60),
                'loc', [], 'org', EventStatus.CONFIRMED, false, null, [:], Instant.EPOCH, Instant.EPOCH)

        then:
        e.kind() == EventKind.EVENT
        e.completedAt() == null
    }

    def "toBuilder copies every field"() {
        given:
        def task = CalendarEvent.builder().id('t1').title('x').kind(EventKind.TASK).completedAt(Instant.EPOCH)
                .startTime(Instant.EPOCH).endTime(Instant.EPOCH).build()

        expect:
        task.toBuilder().build() == task
    }

    def "Reminder JSON round-trips and defaults status/channels"() {
        given:
        def r = Reminder.builder().id('r1').tenantId('t').title('Call Bob').fireAt(Instant.parse('2026-01-01T10:00:00Z'))
                .channels(['telegram']).recurrenceRule('FREQ=DAILY').metadata([(Reminder.META_RRULE_OCCURRENCE): 2]).build()

        when:
        def back = mapper.readValue(mapper.writeValueAsString(r), Reminder)
        def minimal = mapper.readValue('{"id":"r2","title":"x","fireAt":"2026-01-01T10:00:00Z"}', Reminder)

        then:
        back == r
        minimal.status() == ReminderStatus.PENDING
        minimal.channels() == []
        minimal.metadata() == [:]
    }

    def "ReminderOffset maps notification to default channels"() {
        expect:
        new ReminderOffset('notification', 10).channels() == []
        new ReminderOffset(null, 10).channels() == []
        new ReminderOffset('Telegram', 10).channels() == ['telegram']

        when:
        new ReminderOffset('email', -1)

        then:
        thrown(IllegalArgumentException)
    }
}
