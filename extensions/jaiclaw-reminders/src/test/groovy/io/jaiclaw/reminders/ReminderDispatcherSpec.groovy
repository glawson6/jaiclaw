package io.jaiclaw.reminders

import io.jaiclaw.calendar.model.CalendarEvent
import io.jaiclaw.calendar.model.EventKind
import io.jaiclaw.calendar.model.Reminder
import io.jaiclaw.calendar.model.ReminderStatus
import io.jaiclaw.calendar.provider.ReminderConflictException
import io.jaiclaw.channel.ChannelRegistry
import io.jaiclaw.cron.CronJobExecutor
import io.jaiclaw.cron.CronService
import io.jaiclaw.cron.JsonFileCronJobStore
import io.jaiclaw.cron.delivery.ChannelCronDeliveryHandler
import io.jaiclaw.reminders.autoconfigure.ReminderProperties
import io.jaiclaw.reminders.delivery.PlainTextReminderFormatter
import io.jaiclaw.reminders.delivery.ReminderDeliveryService
import io.jaiclaw.reminders.delivery.ReminderEventResolver
import io.jaiclaw.reminders.dispatch.ReminderDispatcher
import io.jaiclaw.reminders.dispatch.ReminderMetadata
import reactor.core.publisher.Mono
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class ReminderDispatcherSpec extends Specification {

    static final Instant NOW = Instant.parse("2026-12-15T15:00:00Z")

    @TempDir
    Path tempDir

    List<String> log = Collections.synchronizedList([])
    FakeReminderProvider provider = new FakeReminderProvider(log)
    RecordingChannel telegram = new RecordingChannel("telegram", log)
    RecordingChannel email = new RecordingChannel("email", log)
    ChannelRegistry registry = new ChannelRegistry()
    ReminderEventResolver resolver = ReminderEventResolver.NONE

    def setup() {
        registry.register(telegram)
        registry.register(email)
    }

    ReminderProperties props(Map overrides = [:]) {
        new ReminderProperties(null, "acme", null, overrides.lookback as Duration, null,
                overrides.channels ?: ["telegram"], [telegram: "123", email: "me@example.com"], "UTC",
                null, overrides.maxAttempts as Integer, null, null, null)
    }

    ReminderDispatcher dispatcher(ReminderProperties p = props()) {
        def delivery = new ReminderDeliveryService(registry, new PlainTextReminderFormatter(), p, resolver)
        new ReminderDispatcher(provider, delivery, p, Clock.fixed(NOW, ZoneOffset.UTC))
    }

    static Reminder reminder(String id, Map extra = [:]) {
        Reminder.builder().id(id).tenantId("acme").title(extra.title ?: "Call Bob")
                .fireAt(extra.fireAt as Instant ?: NOW.minusSeconds(30))
                .status(extra.status as ReminderStatus ?: ReminderStatus.PENDING)
                .snoozedUntil(extra.snoozedUntil as Instant)
                .channels(extra.channels as List<String> ?: [])
                .eventId(extra.eventId as String).calendarId(extra.eventId ? "cal" : null)
                .recurrenceRule(extra.rrule as String)
                .metadata(extra.metadata as Map ?: [:])
                .build()
    }

    def "returns NO_UPDATE when nothing is due"() {
        given:
        provider.put(reminder("future", [fireAt: NOW.plusSeconds(600)]))
        provider.put(reminder("too-old", [fireAt: NOW.minus(Duration.ofHours(3))]))

        expect:
        dispatcher().dispatch() == ChannelCronDeliveryHandler.NO_UPDATE
        telegram.sent.isEmpty()
        !log.any { it.startsWith("markSent") }
    }

    def "claims the reminder before sending it"() {
        given:
        provider.put(reminder("r1"))

        when:
        def summary = dispatcher().dispatch()

        then:
        log == ["listDue", "markSent:r1", "send:telegram"]
        summary == "Reminders due=1 sent=1 skipped=0 failed=0"
        provider.get("r1").status() == ReminderStatus.SENT
        provider.get("r1").sentAt() == NOW
        provider.get("r1").metadata()[Reminder.META_SENT_CHANNELS] == ["telegram"]
        telegram.sent[0].peerId() == "123"
        telegram.sent[0].content().startsWith("Reminder: Call Bob")
        telegram.sent[0].content().contains("[r:r1]")
    }

    def "uses the reminder's own channels over the defaults"() {
        given:
        provider.put(reminder("r1", [channels: ["email", "telegram"]]))

        when:
        dispatcher().dispatch()

        then:
        email.sent.size() == 1
        email.sent[0].peerId() == "me@example.com"
        telegram.sent.size() == 1
    }

    def "a reminder claimed elsewhere is skipped silently"() {
        given:
        provider.put(reminder("r1"))
        provider.markSentError = ReminderConflictException.alreadyClaimed("r1", ReminderStatus.SENT)

        when:
        def summary = dispatcher().dispatch()

        then:
        summary == "Reminders due=1 sent=0 skipped=1 failed=0"
        telegram.sent.isEmpty()
    }

    def "a wrapped conflict is still recognised"() {
        given:
        provider.put(reminder("r1"))
        provider.markSentError = new RuntimeException("409 from server",
                ReminderConflictException.alreadyClaimed("r1", ReminderStatus.SENT))

        expect:
        dispatcher().dispatch().contains("skipped=1")
        telegram.sent.isEmpty()
    }

    def "two instances racing on the same reminder send it once"() {
        given: "instance B listed the reminder before instance A claimed it (stale list)"
        provider.put(reminder("r1"))
        def staleView = Spy(provider)
        staleView.listDueReminders(_, _, _, _) >> reactor.core.publisher.Flux.just(reminder("r1"))
        def p = props()
        def a = dispatcher(p)
        def b = new ReminderDispatcher(staleView, new ReminderDeliveryService(registry, null, p, null), p,
                Clock.fixed(NOW, ZoneOffset.UTC))

        when:
        def first = a.dispatch()
        def second = b.dispatch()

        then:
        first.contains("sent=1")
        second.contains("skipped=1")
        telegram.sent.size() == 1
    }

    def "a non-conflict claim error is not sent and is retried next run"() {
        given:
        provider.put(reminder("r1"))
        provider.markSentError = new IllegalStateException("timeout")

        when:
        def summary = dispatcher().dispatch()

        then:
        summary.contains("claimErrors=1")
        telegram.sent.isEmpty()
        provider.get("r1").status() == ReminderStatus.PENDING

        when:
        provider.markSentError = null
        dispatcher().dispatch()

        then:
        telegram.sent.size() == 1
    }

    def "delivery failing on every channel re-arms the reminder until attempts are exhausted"() {
        given:
        telegram.fail = true
        provider.put(reminder("r1"))
        def d = dispatcher(props(maxAttempts: 2))

        when: "first failure"
        def summary = d.dispatch()

        then: "re-armed (PENDING) with the failure recorded"
        summary == "Reminders due=1 sent=0 skipped=0 failed=1"
        def r = provider.get("r1")
        r.status() == ReminderStatus.PENDING
        r.metadata()[ReminderMetadata.DELIVERY_ATTEMPTS] == 1
        (r.metadata()[ReminderMetadata.DELIVERY_LAST_ERROR] as String).contains("telegram=FAILED")
        d.recentFailures()*.action() == ["REARMED"]

        when: "second failure reaches max-delivery-attempts"
        d.dispatch()

        then: "gives up: stays SENT, flagged"
        def r2 = provider.get("r1")
        r2.status() == ReminderStatus.SENT
        r2.metadata()[ReminderMetadata.DELIVERY_ATTEMPTS] == 2
        r2.metadata()[ReminderMetadata.DELIVERY_FAILED] == true
        d.recentFailures()*.action() == ["REARMED", "GAVE_UP"]

        when: "nothing more is due"
        def third = d.dispatch()

        then:
        third == ChannelCronDeliveryHandler.NO_UPDATE
    }

    def "a re-armed reminder is delivered once the channel recovers"() {
        given:
        telegram.fail = true
        provider.put(reminder("r1"))
        def d = dispatcher()
        d.dispatch()

        when:
        telegram.fail = false
        def summary = d.dispatch()

        then:
        summary.contains("sent=1")
        telegram.sent.size() == 1
        provider.get("r1").status() == ReminderStatus.SENT
    }

    def "a failed snoozed reminder is re-armed as snoozed"() {
        given:
        telegram.fail = true
        def until = NOW.minusSeconds(10)
        provider.put(reminder("r1", [fireAt: NOW.minus(Duration.ofHours(5)), status: ReminderStatus.SNOOZED, snoozedUntil: until]))

        when:
        dispatcher().dispatch()

        then:
        def r = provider.get("r1")
        r.status() == ReminderStatus.SNOOZED
        r.snoozedUntil() == until
        log.contains("snooze:r1")
    }

    def "a failed recurring reminder keeps its series and records the failure"() {
        given:
        telegram.fail = true
        provider.put(reminder("r1", [rrule: "FREQ=DAILY", metadata: [(Reminder.META_RRULE_DTSTART): NOW.minusSeconds(30).toString()]]))
        def d = dispatcher()

        when:
        d.dispatch()

        then:
        def r = provider.get("r1")
        r.status() == ReminderStatus.PENDING
        r.fireAt() == NOW.minusSeconds(30).plus(Duration.ofDays(1))
        r.metadata()[ReminderMetadata.DELIVERY_ATTEMPTS] == 1
        d.recentFailures()*.action() == ["RECURRING_SKIPPED"]
    }

    def "when the failure cannot be recorded it is still logged and kept in recentFailures"() {
        given:
        telegram.fail = true
        provider.failUpdates = true
        provider.put(reminder("r1"))
        def d = dispatcher()

        when:
        d.dispatch()

        then:
        provider.get("r1").status() == ReminderStatus.SENT
        d.recentFailures()*.action() == ["REARM_FAILED"]
    }

    def "an unregistered channel counts as failed, another channel still delivers"() {
        given:
        provider.put(reminder("r1", [channels: ["slack", "telegram"]]))

        expect:
        dispatcher().dispatch().contains("sent=1")
        telegram.sent.size() == 1
    }

    def "a reminder of an already completed task is claimed but not sent"() {
        given:
        provider.put(reminder("r1", [eventId: "e1"]))
        resolver = { r ->
            Optional.of(CalendarEvent.builder().id("e1").title("Call Bob").kind(EventKind.TASK)
                    .startTime(NOW).completedAt(NOW.minusSeconds(60)).build())
        } as ReminderEventResolver

        when:
        def summary = dispatcher().dispatch()

        then:
        summary.contains("skipped=1")
        telegram.sent.isEmpty()
        provider.get("r1").status() == ReminderStatus.SENT
    }

    def "task reminders use the task template with reply hints"() {
        given:
        provider.put(reminder("abcdef123456", [eventId: "e1"]))
        resolver = { r ->
            Optional.of(CalendarEvent.builder().id("e1").title("Call Bob").kind(EventKind.TASK)
                    .startTime(NOW.plus(Duration.ofMinutes(15))).build())
        } as ReminderEventResolver

        when:
        dispatcher().dispatch()

        then:
        telegram.sent[0].content() == "Task due: Call Bob\nDue 15:15 today (in 15 min)\n" +
                "[r:abcdef12] Reply \"done\" when finished, or \"snooze 30m\"."
    }

    def "respects batch limit and lookback"() {
        given:
        def p = new ReminderProperties(null, "acme", null, Duration.ofMinutes(5), 2, ["telegram"],
                [telegram: "1"], "UTC", null, null, null, null, null)
        (1..3).each { provider.put(reminder("r$it", [fireAt: NOW.minusSeconds(it * 10)])) }
        provider.put(reminder("old", [fireAt: NOW.minus(Duration.ofMinutes(10))]))

        when:
        def summary = dispatcher(p).dispatch()

        then:
        summary.startsWith("Reminders due=2 ")
        provider.get("old").status() == ReminderStatus.PENDING
    }

    def "registers itself as an in-memory cron task"() {
        given:
        def cron = new CronService(new JsonFileCronJobStore(tempDir.resolve("jobs.json")),
                new CronJobExecutor({ job -> "unused" }), 1, 10)

        when:
        def d = dispatcher()
        d.register(cron)
        d.register(cron)

        then:
        cron.isTask(ReminderDispatcher.JOB_ID)
        cron.listJobs().findAll { it.id() == ReminderDispatcher.JOB_ID }.size() == 1
        cron.listJobs()[0].schedule() == "* * * * *"
        cron.listJobs()[0].deliveryChannel() == null

        when: "running it through the cron service"
        provider.put(reminder("r1"))
        def result = cron.runNow(ReminderDispatcher.JOB_ID)

        then:
        result.toString().contains("sent=1")
        telegram.sent.size() == 1

        cleanup:
        cron?.stop()
    }

    def "a stuck provider call times out instead of hanging the cron thread"() {
        given:
        def slow = Spy(provider)
        slow.listDueReminders(_, _, _, _) >> reactor.core.publisher.Flux.never()
        def p = new ReminderProperties(null, "acme", null, null, null, ["telegram"], [telegram: "1"], "UTC",
                Duration.ofMillis(100), null, null, null, null)
        def d = new ReminderDispatcher(slow, new ReminderDeliveryService(registry, null, p, null), p,
                Clock.fixed(NOW, ZoneOffset.UTC))

        when:
        d.dispatch()

        then:
        thrown(IllegalStateException)

        when: "the next run is not blocked by the overlap guard"
        d.dispatch()

        then:
        thrown(IllegalStateException)
    }
}
