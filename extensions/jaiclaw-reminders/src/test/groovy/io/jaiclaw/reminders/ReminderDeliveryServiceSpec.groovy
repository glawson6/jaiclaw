package io.jaiclaw.reminders

import io.jaiclaw.calendar.model.CalendarEvent
import io.jaiclaw.calendar.model.EventKind
import io.jaiclaw.calendar.model.Reminder
import io.jaiclaw.channel.ChannelRegistry
import io.jaiclaw.reminders.autoconfigure.ReminderProperties
import io.jaiclaw.reminders.delivery.ChannelOutcome
import io.jaiclaw.reminders.delivery.NoticeKind
import io.jaiclaw.reminders.delivery.PlainTextReminderFormatter
import io.jaiclaw.reminders.delivery.ReminderDeliveryService
import io.jaiclaw.reminders.delivery.ReminderEventResolver
import io.jaiclaw.reminders.delivery.ReminderFormatter
import io.jaiclaw.reminders.delivery.ReminderNotice
import spock.lang.Specification

import java.time.Duration
import java.time.Instant

class ReminderDeliveryServiceSpec extends Specification {

    static final Instant NOW = Instant.parse("2026-12-15T15:00:00Z")

    ChannelRegistry registry = new ChannelRegistry()
    RecordingChannel telegram = new RecordingChannel("telegram")
    RecordingChannel email = new RecordingChannel("email")
    RecordingChannel macos = new RecordingChannel("macos")

    def setup() {
        [telegram, email, macos].each { registry.register(it) }
    }

    ReminderProperties props(List<String> defaults = ["telegram"], Map<String, String> targets = [telegram: "42", email: "me@x.io"],
                             String zone = "America/New_York") {
        new ReminderProperties(null, null, null, null, null, defaults, targets, zone, null, null, null, null, null)
    }

    ReminderDeliveryService service(ReminderProperties p = props(), ReminderEventResolver resolver = null,
                                    ReminderFormatter formatter = null) {
        new ReminderDeliveryService(registry, formatter, p, resolver)
    }

    static Reminder.Builder base() {
        Reminder.builder().id("1a2b3c4d-5e6f").tenantId("t").title("Call Bob").fireAt(NOW)
    }

    def "channels come from the reminder, else the defaults; notification expands to the defaults"() {
        given:
        def s = service(props(["telegram", "macos"]))

        expect:
        s.resolveChannels(base().channels(own).build()) == expected

        where:
        own                          || expected
        []                           || ["telegram", "macos"]
        ["Email"]                    || ["email"]
        ["email", " EMAIL "]         || ["email"]
        ["notification"]             || ["telegram", "macos"]
        ["email", "notification"]    || ["email", "telegram", "macos"]
    }

    def "targets come from configuration; macos needs none"() {
        given:
        def s = service()

        expect:
        s.resolveTarget("telegram") == Optional.of("42")
        s.resolveTarget("EMAIL") == Optional.of("me@x.io")
        s.resolveTarget("macos") == Optional.of(ReminderDeliveryService.LOCAL_PEER)
        s.resolveTarget("sms") == Optional.empty()
    }

    def "delivers to each channel with its target and reports per-channel outcomes"() {
        given:
        def s = service()
        def notice = s.prepare(base().build(), NOW)

        when:
        def report = s.deliver(notice, ["telegram", "email", "macos", "slack"])

        then:
        report.anySucceeded()
        report.succeededChannels() == ["telegram", "email", "macos"]
        report.outcomes()[3].status() == ChannelOutcome.Status.UNKNOWN_CHANNEL
        telegram.sent[0].peerId() == "42"
        telegram.sent[0].channelId() == "telegram"
        email.sent[0].peerId() == "me@x.io"
        macos.sent[0].peerId() == "local"
    }

    def "missing target and failing or throwing adapters are failures, not exceptions"() {
        given:
        def s = service(props(["telegram"], [telegram: "42"]))
        telegram.throwing = true

        when:
        def report = s.deliver(s.prepare(base().build(), NOW), ["telegram", "email"])

        then:
        !report.anySucceeded()
        report.outcomes()*.status() == [ChannelOutcome.Status.FAILED, ChannelOutcome.Status.NO_TARGET]
        report.failureSummary().contains("email=NO_TARGET")
    }

    def "deliverFirstSuccessful stops at the first channel that accepts"() {
        given:
        def s = service()
        telegram.fail = true

        when:
        def report = s.deliverFirstSuccessful(s.prepare(base().build(), NOW), ["telegram", "email", "macos"])

        then:
        report.succeededChannels() == ["email"]
        report.outcomes().size() == 2
        macos.sent.isEmpty()
    }

    def "classifies event, task due, overdue task and standalone reminders"() {
        given:
        def s = service(props(), { r -> Optional.ofNullable(event) } as ReminderEventResolver)
        def reminder = base().eventId(eventId).calendarId("c").offsetMinutes(offset).metadata(meta).build()

        expect:
        s.prepare(reminder, NOW).kind() == kind

        where:
        eventId | offset | meta                 | event                                                                    || kind
        null    | null   | [:]                  | null                                                                     || NoticeKind.REMINDER
        "e1"    | 15     | [:]                  | null                                                                     || NoticeKind.EVENT
        "e1"    | 15     | [:]                  | CalendarEvent.builder().id("e1").startTime(NOW.plusSeconds(900)).build() || NoticeKind.EVENT
        "e1"    | 15     | [:]                  | task(NOW.plusSeconds(900))                                               || NoticeKind.TASK_DUE
        "e1"    | 0      | [:]                  | task(NOW)                                                                || NoticeKind.TASK_DUE
        "e1"    | 0      | [:]                  | task(NOW.minus(Duration.ofHours(2)))                                     || NoticeKind.TASK_OVERDUE
        "e1"    | 15     | [eventKind: "task"]  | null                                                                     || NoticeKind.TASK_DUE
        null    | null   | [kind: "TASK"]       | null                                                                     || NoticeKind.TASK_DUE
    }

    static CalendarEvent task(Instant due) {
        CalendarEvent.builder().id("e1").title("Call Bob").kind(EventKind.TASK).startTime(due).build()
    }

    def "plain-text templates"() {
        given:
        def f = new PlainTextReminderFormatter()
        def zone = java.time.ZoneId.of("America/New_York")
        def r = base().message(msg).build()

        expect:
        f.format(new ReminderNotice(r, kind, event, due, zone, NOW, escalation), "telegram") == text

        where:
        kind                    | msg            | event                                                               | due                         | escalation || text
        NoticeKind.EVENT        | null           | CalendarEvent.builder().title("Standup").location("Room 4").build() | NOW.plusSeconds(900)        | false      || 'Reminder: Call Bob\nStarts 10:15 today (in 15 min)\nWhere: Room 4\n[r:1a2b3c4d] Reply "snooze 10m" to be reminded again, or "ok" to dismiss.'
        NoticeKind.TASK_DUE     | "Ask re. deal" | null                                                                | NOW.plus(Duration.ofDays(1)) | false      || 'Task due: Call Bob\nDue 10:00 tomorrow (in 24 h)\nAsk re. deal\n[r:1a2b3c4d] Reply "done" when finished, or "snooze 30m".'
        NoticeKind.TASK_OVERDUE | null           | null                                                                | NOW.minusSeconds(7500)      | false      || 'Overdue task: Call Bob\nWas due 07:55 today (2 h 5 min ago)\n[r:1a2b3c4d] Reply "done", "snooze 30m" or "move to <day/time>".'
        NoticeKind.REMINDER     | null           | null                                                                | null                        | false      || 'Reminder: Call Bob\n[r:1a2b3c4d] Reply "done" or "snooze 30m".'
        NoticeKind.REMINDER     | null           | null                                                                | null                        | true       || 'Still pending (not acknowledged): Reminder: Call Bob\n[r:1a2b3c4d] Reply "done" or "snooze 30m".'
    }

    def "due time of an offset reminder without a resolvable event is derived from fireAt + offset"() {
        given:
        def s = service()
        def r = base().eventId("e1").offsetMinutes(15).fireAt(NOW).build()

        expect:
        s.prepare(r, NOW).dueAt() == NOW.plusSeconds(900)
    }

    def "a resolver that throws is treated as no event"() {
        given:
        def s = service(props(), { r -> throw new IllegalStateException("calendar down") } as ReminderEventResolver)

        expect:
        s.prepare(base().eventId("e1").build(), NOW).event() == null
    }

    def "a custom formatter is used for every channel"() {
        given:
        def s = service(props(), null, { n, ch -> "custom:" + ch + ":" + n.shortId() } as ReminderFormatter)

        when:
        s.deliver(s.prepare(base().build(), NOW), ["telegram"])

        then:
        telegram.sent[0].content() == "custom:telegram:1a2b3c4d"
    }
}
