package io.jaiclaw.reminders

import io.jaiclaw.calendar.model.CalendarEvent
import io.jaiclaw.calendar.model.EventKind
import io.jaiclaw.calendar.model.Reminder
import io.jaiclaw.calendar.model.ReminderStatus
import io.jaiclaw.channel.ChannelRegistry
import io.jaiclaw.cron.delivery.ChannelCronDeliveryHandler
import io.jaiclaw.reminders.autoconfigure.ReminderProperties
import io.jaiclaw.reminders.delivery.ReminderDeliveryService
import io.jaiclaw.reminders.delivery.ReminderEventResolver
import io.jaiclaw.reminders.dispatch.ReminderEscalator
import io.jaiclaw.reminders.dispatch.ReminderMetadata
import spock.lang.Specification

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class ReminderEscalatorSpec extends Specification {

    static final Instant NOW = Instant.parse("2026-12-15T15:00:00Z")

    FakeReminderProvider provider = new FakeReminderProvider()
    RecordingChannel telegram = new RecordingChannel("telegram")
    RecordingChannel email = new RecordingChannel("email")
    ChannelRegistry registry = new ChannelRegistry()
    ReminderEventResolver resolver = ReminderEventResolver.NONE
    Instant now = NOW

    def setup() {
        registry.register(telegram)
        registry.register(email)
    }

    ReminderProperties props(List<String> escalationChannels = ["email", "telegram"]) {
        def esc = new ReminderProperties.Escalation(true, Duration.ofMinutes(15), escalationChannels, null, Duration.ofHours(24))
        new ReminderProperties(null, "acme", null, null, null, ["telegram"], [telegram: "42", email: "me@x.io"],
                "UTC", null, null, null, esc, null)
    }

    ReminderEscalator escalator(ReminderProperties p = props()) {
        def clock = Stub(Clock) { instant() >> { now } }
        new ReminderEscalator(provider, new ReminderDeliveryService(registry, null, p, resolver), p, clock)
    }

    static Reminder sent(String id, Instant sentAt, Map extra = [:]) {
        Reminder.builder().id(id).tenantId("acme").title("Call Bob").fireAt(sentAt)
                .status(extra.status as ReminderStatus ?: ReminderStatus.SENT).sentAt(sentAt)
                .ackedAt(extra.ackedAt as Instant).eventId(extra.eventId as String)
                .metadata(extra.metadata as Map ?: [:]).build()
    }

    def "escalates an unacknowledged reminder once, on the first escalation channel that works"() {
        given:
        provider.put(sent("r1", NOW.minus(Duration.ofMinutes(20))))
        def e = escalator()

        when:
        def summary = e.escalate()

        then:
        summary == "Escalations eligible=1 sent=1 failed=0 skipped=0"
        email.sent.size() == 1
        email.sent[0].peerId() == "me@x.io"
        email.sent[0].content().startsWith("Still pending (not acknowledged): Reminder: Call Bob")
        telegram.sent.isEmpty()

        and: "tracked in metadata; status unchanged"
        def r = provider.get("r1")
        r.status() == ReminderStatus.SENT
        r.metadata()[ReminderMetadata.ESCALATED_FOR_SENT_AT] == NOW.minus(Duration.ofMinutes(20)).toString()
        r.metadata()[ReminderMetadata.ESCALATED_AT] == NOW.toString()
        r.metadata()[ReminderMetadata.ESCALATED_CHANNEL] == "email"

        when: "later runs, and a fresh escalator (restart), do not escalate again"
        now = NOW.plus(Duration.ofMinutes(30))
        def again = e.escalate()
        def afterRestart = escalator().escalate()

        then:
        again == ChannelCronDeliveryHandler.NO_UPDATE
        afterRestart == ChannelCronDeliveryHandler.NO_UPDATE
        email.sent.size() == 1
    }

    def "falls through to the next channel when the first fails"() {
        given:
        email.fail = true
        provider.put(sent("r1", NOW.minus(Duration.ofMinutes(20))))

        when:
        escalator().escalate()

        then:
        telegram.sent.size() == 1
        provider.get("r1").metadata()[ReminderMetadata.ESCALATED_CHANNEL] == "telegram"
    }

    def "uses the reminder's own channels when no escalation channels are configured"() {
        given:
        provider.put(sent("r1", NOW.minus(Duration.ofMinutes(20))))

        when:
        escalator(props([])).escalate()

        then:
        telegram.sent.size() == 1
        email.sent.isEmpty()
    }

    def "ignores acknowledged, too recent, too old and non-SENT reminders"() {
        given:
        provider.put(sent("acked", NOW.minus(Duration.ofMinutes(20)), [ackedAt: NOW.minusSeconds(60)]))
        provider.put(sent("recent", NOW.minus(Duration.ofMinutes(5))))
        provider.put(sent("ancient", NOW.minus(Duration.ofDays(3))))
        provider.put(sent("acked-status", NOW.minus(Duration.ofMinutes(20)), [status: ReminderStatus.ACKED]))
        provider.put(sent("pending", NOW.minus(Duration.ofMinutes(20)), [status: ReminderStatus.PENDING]))

        expect:
        escalator().escalate() == ChannelCronDeliveryHandler.NO_UPDATE
        email.sent.isEmpty()
        telegram.sent.isEmpty()
    }

    def "skips reminders of completed tasks"() {
        given:
        provider.put(sent("r1", NOW.minus(Duration.ofMinutes(20)), [eventId: "e1"]))
        resolver = { r ->
            Optional.of(CalendarEvent.builder().id("e1").kind(EventKind.TASK).startTime(NOW).completedAt(NOW).build())
        } as ReminderEventResolver

        expect:
        escalator().escalate().contains("skipped=1")
        email.sent.isEmpty()
    }

    def "without metadata support the escalator tracks escalations in memory"() {
        given:
        provider.failUpdates = true
        provider.put(sent("r1", NOW.minus(Duration.ofMinutes(20))))
        def e = escalator()

        when:
        e.escalate()
        e.escalate()

        then:
        email.sent.size() == 1
    }

    def "a reminder that fires again (new sentAt) can be escalated again"() {
        given:
        def first = NOW.minus(Duration.ofMinutes(20))
        provider.put(sent("r1", first))
        def e = escalator()
        e.escalate()

        when: "snoozed and re-sent later"
        def resent = NOW.plus(Duration.ofMinutes(40))
        provider.put(provider.get("r1").toBuilder().sentAt(resent).build())
        now = resent.plus(Duration.ofMinutes(16))
        e.escalate()

        then:
        email.sent.size() == 2
    }

    def "an escalation failing on every channel is logged and counted"() {
        given:
        email.fail = true
        telegram.fail = true
        provider.put(sent("r1", NOW.minus(Duration.ofMinutes(20))))

        expect:
        escalator().escalate() == "Escalations eligible=1 sent=0 failed=1 skipped=0"
    }
}
