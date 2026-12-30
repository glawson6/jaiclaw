package io.jaiclaw.calendar.provider

import io.jaiclaw.calendar.model.Reminder
import io.jaiclaw.calendar.model.ReminderStatus
import spock.lang.Specification

import java.time.Duration
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/**
 * Behaviour every {@link ReminderProvider} must share. Run against the in-memory provider
 * and against Redis (Testcontainers).
 */
abstract class ReminderProviderContractSpec extends Specification {

    static final String T = 'tenant-a'
    static final Instant AS_OF = Instant.parse('2030-01-01T09:00:00Z')

    abstract ReminderProvider createProvider()

    ReminderProvider provider

    def setup() {
        provider = createProvider()
    }

    Reminder create(Map fields = [:]) {
        def b = Reminder.builder().tenantId(T).title('Call Bob').fireAt(AS_OF)
        fields.each { k, v -> b."$k"(v) }
        provider.createReminder(b.build()).block()
    }

    def "create assigns id, PENDING and timestamps; get returns it; unknown id is empty"() {
        when:
        def r = create(channels: ['telegram'])

        then:
        r.id()
        r.status() == ReminderStatus.PENDING
        r.createdAt() && r.updatedAt()
        provider.getReminder(T, r.id()).block() == r
        provider.getReminder(T, 'nope').block() == null
    }

    def "listDueReminders returns armed reminders in [asOf - lookback, asOf], ordered"() {
        given:
        create(title: 'too old', fireAt: AS_OF.minus(Duration.ofMinutes(90)))
        def b = create(title: 'b', fireAt: AS_OF.minus(Duration.ofMinutes(30)))
        def a = create(title: 'a', fireAt: AS_OF.minus(Duration.ofMinutes(45)))
        def edge = create(title: 'edge', fireAt: AS_OF)
        create(title: 'future', fireAt: AS_OF.plusSeconds(60))
        def cancelled = create(title: 'cancelled', fireAt: AS_OF.minusSeconds(60))
        provider.updateReminder(T, cancelled.id(), [status: 'CANCELLED']).block()

        when:
        def due = provider.listDueReminders(T, AS_OF, Duration.ofMinutes(60), null).collectList().block()

        then:
        due*.title() == ['a', 'b', 'edge']

        and: 'limit applies after ordering'
        provider.listDueReminders(T, AS_OF, Duration.ofMinutes(60), 1).collectList().block()*.id() == [a.id()]
    }

    def "a snoozed reminder is due at snoozedUntil, not at fireAt"() {
        given:
        def r = create(fireAt: AS_OF.minusSeconds(120))
        def until = AS_OF.plus(Duration.ofMinutes(30))

        when:
        def snoozed = provider.snooze(T, r.id(), until).block()

        then:
        snoozed.status() == ReminderStatus.SNOOZED
        snoozed.snoozedUntil() == until
        provider.listDueReminders(T, AS_OF, Duration.ofMinutes(60)).collectList().block().isEmpty()
        provider.listDueReminders(T, until, Duration.ofMinutes(5)).collectList().block()*.id() == [r.id()]
    }

    def "markSent is a claim: the first caller wins, the second gets a conflict"() {
        given:
        def r = create(fireAt: AS_OF.minusSeconds(10))

        when:
        def sent = provider.markSent(T, r.id(), AS_OF, ['telegram', 'macos']).block()

        then:
        sent.status() == ReminderStatus.SENT
        sent.sentAt() == AS_OF
        sent.metadata()[Reminder.META_SENT_CHANNELS] == ['telegram', 'macos']
        provider.listDueReminders(T, AS_OF, Duration.ofMinutes(60)).collectList().block().isEmpty()

        when:
        provider.markSent(T, r.id(), AS_OF, []).block()

        then:
        def e = thrown(ReminderConflictException)
        e.message.startsWith('Reminder already claimed')
    }

    def "concurrent markSent calls never double-send"() {
        given:
        def r = create(fireAt: AS_OF.minusSeconds(10))
        int threads = 8
        def start = new CountDownLatch(1)
        def pool = Executors.newFixedThreadPool(threads)

        when:
        def futures = (1..threads).collect {
            pool.submit({
                start.await()
                try {
                    provider.markSent(T, r.id(), AS_OF, []).block()
                    return 'won'
                } catch (ReminderConflictException ignored) {
                    return 'conflict'
                }
            } as Callable<String>)
        }
        start.countDown()
        def outcomes = futures*.get()
        pool.shutdown()

        then:
        outcomes.count('won') == 1
        outcomes.count('conflict') == threads - 1
        provider.getReminder(T, r.id()).block().status() == ReminderStatus.SENT
    }

    def "markSent on a recurring reminder records the send and re-arms the next occurrence"() {
        given:
        def r = create(fireAt: AS_OF, recurrenceRule: 'FREQ=DAILY;COUNT=2')

        when:
        def next = provider.markSent(T, r.id(), AS_OF.plusSeconds(5), []).block()

        then:
        next.status() == ReminderStatus.PENDING
        next.fireAt() == AS_OF.plus(Duration.ofDays(1))
        next.sentAt() == AS_OF.plusSeconds(5)
        provider.listDueReminders(T, AS_OF.plus(Duration.ofDays(1)), Duration.ofMinutes(1)).collectList().block()*.id() == [r.id()]

        when: 'the last occurrence is sent'
        def last = provider.markSent(T, r.id(), AS_OF.plus(Duration.ofDays(1)), []).block()

        then:
        last.status() == ReminderStatus.SENT
    }

    def "acknowledge → ACKED"() {
        given:
        def r = create()
        provider.markSent(T, r.id(), AS_OF, []).block()

        when:
        def acked = provider.acknowledge(T, r.id(), AS_OF.plusSeconds(60)).block()

        then:
        acked.status() == ReminderStatus.ACKED
        acked.ackedAt() == AS_OF.plusSeconds(60)
    }

    def "update with a new fireAt re-arms a SENT reminder; status accepts only PENDING or CANCELLED"() {
        given:
        def r = create(fireAt: AS_OF.minusSeconds(10))
        provider.markSent(T, r.id(), AS_OF, []).block()
        def later = AS_OF.plus(Duration.ofHours(2))

        when:
        def rearmed = provider.updateReminder(T, r.id(), [fireAt: later.toString(), title: 'Call Bob again']).block()

        then:
        rearmed.status() == ReminderStatus.PENDING
        rearmed.fireAt() == later
        rearmed.title() == 'Call Bob again'
        provider.listDueReminders(T, later, Duration.ofMinutes(1)).collectList().block()*.id() == [r.id()]

        when:
        provider.updateReminder(T, r.id(), [status: 'ACKED']).block()

        then:
        thrown(IllegalArgumentException)

        when:
        def cancelled = provider.updateReminder(T, r.id(), [status: 'CANCELLED']).block()

        then:
        cancelled.status() == ReminderStatus.CANCELLED
        provider.listDueReminders(T, later, Duration.ofMinutes(1)).collectList().block().isEmpty()
    }

    def "listReminders filters by event and status, ordered by fireAt"() {
        given:
        def e2 = create(eventId: 'e1', offsetMinutes: 5, fireAt: AS_OF.plusSeconds(200))
        def e1 = create(eventId: 'e1', offsetMinutes: 10, fireAt: AS_OF.plusSeconds(100))
        def other = create(eventId: 'e2', fireAt: AS_OF)
        def standalone = create(fireAt: AS_OF.minusSeconds(100))
        provider.markSent(T, standalone.id(), AS_OF, []).block()

        expect:
        provider.listReminders(T, 'e1', null, null).collectList().block()*.id() == [e1.id(), e2.id()]
        provider.listReminders(T, null, ReminderStatus.SENT, null).collectList().block()*.id() == [standalone.id()]
        provider.listReminders(T, null, null, null).collectList().block()*.id() == [standalone.id(), other.id(), e1.id(), e2.id()]
        provider.listReminders(T, null, null, 2).collectList().block().size() == 2
    }

    def "rescheduleForEvent moves offset reminders; cancelForEvent cancels armed ones"() {
        given:
        def r = create(eventId: 'e1', offsetMinutes: 15, fireAt: AS_OF.minus(Duration.ofMinutes(15)))
        def newStart = AS_OF.plus(Duration.ofHours(3))

        when:
        def moved = provider.rescheduleForEvent(T, 'e1', newStart).collectList().block()

        then:
        moved*.id() == [r.id()]
        provider.getReminder(T, r.id()).block().fireAt() == newStart.minus(Duration.ofMinutes(15))
        provider.listDueReminders(T, newStart, Duration.ofMinutes(30)).collectList().block()*.id() == [r.id()]

        when:
        def cancelled = provider.cancelForEvent(T, 'e1').collectList().block()

        then:
        cancelled*.status() == [ReminderStatus.CANCELLED]
        provider.listDueReminders(T, newStart, Duration.ofMinutes(30)).collectList().block().isEmpty()
        provider.cancelForEvent(T, 'e1').collectList().block().isEmpty()
    }

    def "delete removes the reminder; missing reminders are not found"() {
        given:
        def r = create(eventId: 'e1', offsetMinutes: 0)

        when:
        provider.deleteReminder(T, r.id()).block()

        then:
        provider.getReminder(T, r.id()).block() == null
        provider.listReminders(T, 'e1', null, null).collectList().block().isEmpty()
        provider.listDueReminders(T, AS_OF, Duration.ofMinutes(5)).collectList().block().isEmpty()

        when:
        provider.deleteReminder(T, r.id()).block()

        then:
        def e = thrown(CalendarNotFoundException)
        e.message == "Reminder not found: ${r.id()}"

        when:
        provider.acknowledge(T, 'missing', AS_OF).block()

        then:
        thrown(CalendarNotFoundException)
    }

    def "tenants are isolated"() {
        given:
        def r = create()

        expect:
        provider.getReminder('tenant-b', r.id()).block() == null
        provider.listReminders('tenant-b', null, null, null).collectList().block().isEmpty()
        provider.listDueReminders('tenant-b', AS_OF, Duration.ofMinutes(5)).collectList().block().isEmpty()
    }
}
