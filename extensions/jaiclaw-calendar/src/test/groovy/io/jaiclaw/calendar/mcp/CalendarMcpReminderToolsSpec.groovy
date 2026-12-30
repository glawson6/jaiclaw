package io.jaiclaw.calendar.mcp

import io.jaiclaw.calendar.config.CalendarProperties
import io.jaiclaw.calendar.provider.InMemoryCalendarProvider
import io.jaiclaw.calendar.provider.InMemoryReminderProvider
import io.jaiclaw.calendar.service.CalendarService
import io.jaiclaw.calendar.service.ReminderService
import io.jaiclaw.calendar.tool.CalendarTools
import io.jaiclaw.calendar.util.CalendarEventValidator
import io.jaiclaw.core.tenant.DefaultTenantContext
import spock.lang.Specification
import spock.lang.Unroll
import tools.jackson.databind.JsonNode

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * MCP surface vs the calendar OpenAPI contract (openapi.yaml, x-mcp annotations).
 */
class CalendarMcpReminderToolsSpec extends Specification {

    /** Every operation the spec exposes, by x-mcp name. */
    static final List<String> SPEC_EXPOSED = [
            'list_calendars', 'create_calendar',                                      // Calendars
            'list_events', 'create_event', 'get_event', 'update_event', 'delete_event', // Events
            'list_reminders', 'create_reminder', 'list_due_reminders', 'get_reminder',  // Reminders
            'update_reminder', 'delete_reminder', 'ack_reminder', 'snooze_reminder',
            'complete_task', 'list_open_tasks']                                       // Tasks
    /** Pre-contract tools that are kept. */
    static final List<String> LEGACY = ['get_available_slots', 'time_lookup']
    /** x-mcp: {expose: false} operations — must never be tools under any spelling. */
    static final List<String> NOT_EXPOSED = [
            'mark_reminder_sent', 'markReminderSent', 'list_event_reminders', 'listEventReminders',
            'login_basic', 'oauth_callback', 'refresh_token']

    def mapper = CalendarTools.createObjectMapper()
    CalendarMcpToolProvider provider
    Instant start

    def setup() {
        def properties = CalendarProperties.defaults()
        def calendarProvider = new InMemoryCalendarProvider()
        def reminderService = new ReminderService(new InMemoryReminderProvider(), calendarProvider,
                properties.defaultCalendarName(), Clock.systemUTC())
        def calendarService = new CalendarService(calendarProvider, reminderService)
        provider = new CalendarMcpToolProvider(calendarService, reminderService, properties,
                new CalendarEventValidator(properties), mapper)
        start = Instant.now().plus(Duration.ofDays(1)).truncatedTo(ChronoUnit.SECONDS)
    }

    JsonNode ok(String tool, Map args) {
        def result = provider.execute(tool, args, null)
        assert !result.isError(): "${tool} failed: ${result.content()}"
        mapper.readTree(result.content())
    }

    String err(String tool, Map args) {
        def result = provider.execute(tool, args, null)
        assert result.isError(): "${tool} unexpectedly succeeded: ${result.content()}"
        result.content()
    }

    JsonNode schema(String tool) {
        mapper.readTree(provider.getTools().find { it.name() == tool }.inputSchema())
    }

    def "exactly the spec-exposed tools (plus the two legacy tools) are present"() {
        expect:
        provider.getTools()*.name() as Set == (SPEC_EXPOSED + LEGACY) as Set
        provider.getTools().size() == SPEC_EXPOSED.size() + LEGACY.size()
    }

    def "operations marked x-mcp expose:false are not tools and cannot be called"() {
        expect:
        NOT_EXPOSED.every { name -> !provider.getTools()*.name().contains(name) }
        NOT_EXPOSED.every { name -> provider.execute(name, [reminderId: 'r'], null).content().startsWith('Unknown tool') }
    }

    @Unroll
    def "#tool schema is a JSON object schema with a description"() {
        expect:
        schema(tool).get('type').asText() == 'object'
        schema(tool).get('properties') != null
        !provider.getTools().find { it.name() == tool }.description().isBlank()

        where:
        tool << SPEC_EXPOSED + LEGACY
    }

    def "schemas mirror the operation parameters and request bodies"() {
        expect: 'create_event: EventCreateRequest additions'
        def ce = schema('create_event').get('properties')
        ce.get('kind').get('enum')*.asText() == ['event', 'task']
        ce.get('reminders').get('items').get('properties').get('type').get('enum')*.asText() ==
                ['email', 'notification', 'sms', 'telegram', 'macos']
        ce.get('reminders').get('items').get('properties').get('minutes').get('maximum').asInt() == 43200
        ce.has('attendees') && ce.has('recurrenceRule') && ce.has('allDay')
        schema('create_event').get('required')*.asText() == ['title']

        and: 'update_event gains kind'
        schema('update_event').get('properties').get('kind').get('enum')*.asText() == ['event', 'task']

        and: 'reminder operations'
        schema('create_reminder').get('properties').propertyNames().toList().containsAll(
                ['title', 'message', 'eventId', 'calendarId', 'fireAt', 'offsetMinutes', 'channels', 'recurrenceRule', 'tenantId'])
        schema('list_reminders').get('properties').get('status').get('enum')*.asText() ==
                ['PENDING', 'SENT', 'ACKED', 'SNOOZED', 'CANCELLED']
        schema('list_due_reminders').get('properties').get('lookbackMinutes').get('maximum').asInt() == 10080
        schema('list_due_reminders').get('properties').has('asOf')
        schema('update_reminder').get('properties').get('status').get('enum')*.asText() == ['PENDING', 'CANCELLED']
        schema('snooze_reminder').get('properties').propertyNames().toList().containsAll(['reminderId', 'minutes', 'until'])
        ['get_reminder', 'delete_reminder', 'ack_reminder', 'snooze_reminder', 'update_reminder'].every {
            schema(it).get('required')*.asText() == ['reminderId']
        }
        schema('complete_task').get('required')*.asText() == ['eventId']
        schema('complete_task').get('properties').has('calendarId')
        schema('list_open_tasks').get('properties').propertyNames().toList().containsAll(['dueBefore', 'limit'])
        schema('get_event').get('required')*.asText() == ['eventId']
    }

    def "task lifecycle over MCP: create with reminders, snooze, ack, move, complete"() {
        when: 'create a task with two reminders'
        def created = ok('create_event', [title: 'Call Bob', kind: 'task', startTime: start.toString(),
                                          attendees: ['bob@example.com'], allDay: false,
                                          reminders: [[type: 'telegram', minutes: 10], [type: 'notification', minutes: 0]]])
        def taskId = created.get('event').get('id').asText()

        then:
        created.get('event').get('kind').asText() == 'task'
        created.get('event').get('attendees').get(0).get('email').asText() == 'bob@example.com'
        created.get('reminders').size() == 2
        created.get('reminders')*.get('channels')*.size() as Set == [0, 1] as Set

        when:
        def listed = ok('list_reminders', [eventId: taskId])
        def tenMin = listed.get('reminders').find { it.get('offsetMinutes').asInt() == 10 }
        def reminderId = tenMin.get('id').asText()

        then:
        listed.get('count').asInt() == 2
        Instant.parse(tenMin.get('fireAt').asText()) == start.minus(Duration.ofMinutes(10))
        ok('get_event', [eventId: taskId]).get('reminders').size() == 2
        ok('list_open_tasks', [:]).get('count').asInt() == 1

        when: 'snooze 30m then ack'
        def snoozed = ok('snooze_reminder', [reminderId: reminderId, minutes: 30])
        def acked = ok('ack_reminder', [reminderId: reminderId])

        then:
        snoozed.get('reminder').get('status').asText() == 'SNOOZED'
        acked.get('reminder').get('status').asText() == 'ACKED'

        when: 'move the task an hour later'
        def newStart = start.plus(Duration.ofHours(1))
        ok('update_event', [eventId: taskId, startTime: newStart.toString(),
                            endTime: newStart.plus(Duration.ofMinutes(30)).toString()])
        def zero = ok('list_reminders', [eventId: taskId]).get('reminders').find { it.get('offsetMinutes').asInt() == 0 }

        then:
        Instant.parse(zero.get('fireAt').asText()) == newStart

        when: 'complete'
        def done = ok('complete_task', [eventId: taskId])

        then:
        done.get('task').get('completedAt') != null
        ok('list_reminders', [eventId: taskId, status: 'PENDING']).get('count').asInt() == 0
        ok('list_open_tasks', [:]).get('count').asInt() == 0
    }

    def "standalone reminder: create, due, update, delete"() {
        given:
        def fireAt = start.plus(Duration.ofHours(2))

        when:
        def r = ok('create_reminder', [title: 'Stretch', fireAt: fireAt.toString(), channels: ['macos'],
                                       recurrenceRule: 'FREQ=DAILY']).get('reminder')
        def id = r.get('id').asText()

        then:
        r.get('status').asText() == 'PENDING'
        ok('list_due_reminders', [asOf: fireAt.toString(), lookbackMinutes: 5]).get('reminders')*.get('id')*.asText() == [id]
        ok('list_due_reminders', [asOf: fireAt.minusSeconds(600).toString(), lookbackMinutes: 5]).get('count').asInt() == 0

        when:
        def updated = ok('update_reminder', [reminderId: id, status: 'CANCELLED'])

        then:
        updated.get('reminder').get('status').asText() == 'CANCELLED'

        when:
        ok('delete_reminder', [reminderId: id])

        then:
        err('get_reminder', [reminderId: id]) == "Reminder not found: ${id}"
    }

    def "errors carry the same message as the REST error"() {
        given:
        def event = ok('create_event', [title: 'Meeting', startTime: start.toString(),
                                        endTime: start.plus(Duration.ofHours(1)).toString()]).get('event')

        expect:
        err('complete_task', [eventId: event.get('id').asText()]).contains('is not a task')
        err('complete_task', [eventId: 'nope']) == 'Event not found: nope'
        err('get_event', [eventId: 'nope']) == 'Event not found: nope'
        err('ack_reminder', [reminderId: 'nope']) == 'Reminder not found: nope'
        err('snooze_reminder', [reminderId: 'nope', minutes: 5, until: start.toString()]) == 'Give exactly one of minutes or until'
        err('update_reminder', [reminderId: 'nope', status: 'SENT']).contains('Reminder not found')
        err('create_reminder', [fireAt: start.toString()]) == 'Standalone reminders need a title'
        err('create_reminder', [title: 'x', fireAt: 'tomorrow']).contains('ISO-8601')
        err('list_reminders', [status: 'DONE']).contains('Unknown reminder status')
        err('create_event', [title: 'x', kind: 'chore', startTime: start.toString()]).contains('Unknown event kind')
    }

    def "a task needs only a due time; a plain event without endTime is rejected"() {
        expect:
        ok('create_event', [title: 'Pay rent', kind: 'task', startTime: start.toString()]).get('event').get('kind').asText() == 'task'
        err('create_event', [title: 'Meeting', startTime: start.toString()]).contains('Provide startTime+endTime')
    }

    def "reminder tools honour the caller's tenant"() {
        given:
        def tenantA = new DefaultTenantContext('tenant-a', 'A')
        def created = provider.execute('create_reminder', [title: 'A only', fireAt: start.toString()], tenantA)
        def id = mapper.readTree(created.content()).get('reminder').get('id').asText()

        expect:
        !created.isError()
        provider.execute('get_reminder', [reminderId: id], tenantA).isError() == false
        provider.execute('get_reminder', [reminderId: id], new DefaultTenantContext('tenant-b', 'B')).isError()
        provider.execute('list_reminders', [tenantId: 'tenant-b'], tenantA).content() == 'cross-tenant access denied'
    }
}
