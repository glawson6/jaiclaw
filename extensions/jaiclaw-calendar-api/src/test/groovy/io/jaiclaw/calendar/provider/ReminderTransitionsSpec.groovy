package io.jaiclaw.calendar.provider

import io.jaiclaw.calendar.model.Reminder
import io.jaiclaw.calendar.model.ReminderStatus
import spock.lang.Specification
import spock.lang.Unroll

import java.time.Instant

class ReminderTransitionsSpec extends Specification {

    static final Instant T0 = Instant.parse('2026-01-05T09:00:00Z')

    Reminder pending(Map overrides = [:]) {
        def b = Reminder.builder().id('r1').tenantId('t').title('x').fireAt(T0).status(ReminderStatus.PENDING)
        overrides.each { k, v -> b."$k"(v) }
        ReminderTransitions.prepareNew(b.build(), T0.minusSeconds(3600))
    }

    @Unroll
    def "markSent from armed #status → SENT"() {
        when:
        def sent = ReminderTransitions.markSent(pending().toBuilder().status(status).build(), T0, ['telegram'])

        then:
        sent.status() == ReminderStatus.SENT
        sent.sentAt() == T0
        sent.metadata()[Reminder.META_SENT_CHANNELS] == ['telegram']

        where:
        status << [ReminderStatus.PENDING, ReminderStatus.SNOOZED]
    }

    @Unroll
    def "markSent from #status is a conflict"() {
        when:
        ReminderTransitions.markSent(pending().toBuilder().status(status).build(), T0, [])

        then:
        def e = thrown(ReminderConflictException)
        e.message.startsWith(ReminderConflictException.ALREADY_CLAIMED)
        e.currentStatus() == status

        where:
        status << [ReminderStatus.SENT, ReminderStatus.ACKED, ReminderStatus.CANCELLED]
    }

    def "markSent on a recurring reminder re-arms the next occurrence"() {
        given:
        def r = pending(recurrenceRule: 'FREQ=WEEKLY;BYDAY=MO,WE')

        when:
        def next = ReminderTransitions.markSent(r, T0.plusSeconds(30), [])

        then:
        next.status() == ReminderStatus.PENDING
        next.fireAt() == Instant.parse('2026-01-07T09:00:00Z')
        next.sentAt() == T0.plusSeconds(30)
        next.metadata()[Reminder.META_RRULE_OCCURRENCE] == 2
        next.metadata()[Reminder.META_RRULE_DTSTART] == T0.toString()
    }

    def "a late send skips missed occurrences and COUNT ends the series"() {
        given:
        def r = pending(recurrenceRule: 'FREQ=DAILY;COUNT=3')

        when: "sent two and a half days late"
        def next = ReminderTransitions.markSent(r, T0.plusSeconds(2 * 86400 + 3600), [])

        then: "occurrences 2 and 3 are in the past, so the series is finished"
        next.status() == ReminderStatus.SENT
    }

    def "ack keeps a re-armed recurring reminder PENDING, otherwise ACKED"() {
        given:
        def recurring = ReminderTransitions.markSent(pending(recurrenceRule: 'FREQ=DAILY'), T0, [])
        def single = ReminderTransitions.markSent(pending(), T0, [])

        expect:
        ReminderTransitions.acknowledge(recurring, T0).status() == ReminderStatus.PENDING
        ReminderTransitions.acknowledge(recurring, T0).ackedAt() == T0
        ReminderTransitions.acknowledge(single, T0).status() == ReminderStatus.ACKED
    }

    def "update: new fireAt re-arms, status only PENDING/CANCELLED, unknown fields rejected"() {
        given:
        def sent = ReminderTransitions.markSent(pending(), T0, [])

        expect:
        ReminderTransitions.applyUpdates(sent, [fireAt: '2026-02-01T00:00:00Z'], T0).status() == ReminderStatus.PENDING
        ReminderTransitions.applyUpdates(sent, [status: 'CANCELLED'], T0).status() == ReminderStatus.CANCELLED
        ReminderTransitions.applyUpdates(sent, [title: 'new'], T0).status() == ReminderStatus.SENT

        when:
        ReminderTransitions.applyUpdates(sent, [status: 'SENT'], T0)
        then:
        thrown(IllegalArgumentException)

        when:
        ReminderTransitions.applyUpdates(sent, [bogus: 1], T0)
        then:
        thrown(IllegalArgumentException)
    }

    def "metadata update merges keys, null removes a key, status and fireAt are untouched"() {
        given:
        def sent = ReminderTransitions.markSent(pending(), T0, ['telegram'])
        def withAttempts = ReminderTransitions.applyUpdates(sent, [metadata: ['delivery.attempts': 1, 'note': 'x']], T0)

        when:
        def updated = ReminderTransitions.applyUpdates(withAttempts, [metadata: ['delivery.attempts': 2, 'note': null]], T0)

        then:
        updated.metadata()['delivery.attempts'] == 2
        !updated.metadata().containsKey('note')
        updated.metadata()[Reminder.META_SENT_CHANNELS] == ['telegram']
        updated.status() == ReminderStatus.SENT
        updated.fireAt() == sent.fireAt()
    }

    def "metadata update rejects server-managed rrule.* keys"() {
        when:
        ReminderTransitions.applyUpdates(pending(), [metadata: [(Reminder.META_RRULE_OCCURRENCE): 9]], T0)

        then:
        def e = thrown(IllegalArgumentException)
        e.message.contains('managed by the server')
    }

    def "reschedule follows the event:armed stays PENDING, sent re-arms only for a future time, cancelled untouched"() {
        given:
        def linked = pending(eventId: 'e1', offsetMinutes: 15)
        def newStart = T0.plusSeconds(86400)

        expect:
        ReminderTransitions.rescheduleForEvent(linked, newStart, T0).get().fireAt() == newStart.minusSeconds(900)
        ReminderTransitions.rescheduleForEvent(
                ReminderTransitions.markSent(linked, T0, []), newStart, T0).get().status() == ReminderStatus.PENDING
        ReminderTransitions.rescheduleForEvent(
                linked.toBuilder().status(ReminderStatus.CANCELLED).build(), newStart, T0).isEmpty()
        ReminderTransitions.rescheduleForEvent(pending(eventId: 'e1'), newStart, T0).isEmpty() // no offset
    }

    def "cancelForEvent only touches armed reminders"() {
        expect:
        ReminderTransitions.cancelForEvent(pending(), T0).get().status() == ReminderStatus.CANCELLED
        ReminderTransitions.cancelForEvent(ReminderTransitions.markSent(pending(), T0, []), T0).isEmpty()
    }

    def "snooze refuses a cancelled reminder"() {
        when:
        ReminderTransitions.snooze(pending().toBuilder().status(ReminderStatus.CANCELLED).build(), T0, T0)

        then:
        thrown(IllegalArgumentException)
    }
}
