package io.jaiclaw.cron

import spock.lang.Specification
import spock.lang.Unroll

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

class CronScheduleComputerSpec extends Specification {

    CronScheduleComputer computer = new CronScheduleComputer()

    // 2026-01-01 is a Thursday
    static final Instant NEW_YEAR = Instant.parse("2026-01-01T00:00:00Z")

    @Unroll
    def "'#expr' after 2026-01-01T00:00Z fires at #expected"() {
        expect:
        computer.nextFireTime(expr, "UTC", NEW_YEAR) == Optional.of(Instant.parse(expected))

        where:
        expr                    || expected
        "* * * * *"             || "2026-01-01T00:01:00Z"
        "*/15 * * * *"          || "2026-01-01T00:15:00Z"
        "5,35 * * * *"          || "2026-01-01T00:05:00Z"
        "10-20/5 3 * * *"       || "2026-01-01T03:10:00Z"
        "7/20 3 * * *"          || "2026-01-01T03:07:00Z"
        "0 9 * * *"             || "2026-01-01T09:00:00Z"
        "0 7 * * MON-FRI"       || "2026-01-01T07:00:00Z"
        "0 7 * * SAT,SUN"       || "2026-01-03T07:00:00Z"
        "0 7 * * sun"           || "2026-01-04T07:00:00Z"
        "30 8 * * 7"            || "2026-01-04T08:30:00Z"
        "30 8 * * 0"            || "2026-01-04T08:30:00Z"
        "0 22 * * FRI-SUN"      || "2026-01-02T22:00:00Z"
        "0 0 ? * MON"           || "2026-01-05T00:00:00Z"
        "0 12 * JAN-MAR MON"    || "2026-01-05T12:00:00Z"
        "0 0 * feb *"           || "2026-02-01T00:00:00Z"
        "0 0 1 */3 *"           || "2026-04-01T00:00:00Z"
        "0 0 13 * *"            || "2026-01-13T00:00:00Z"
        "0 0 29 2 *"            || "2028-02-29T00:00:00Z"
        "@daily"                || "2026-01-02T00:00:00Z"
        "@hourly"               || "2026-01-01T01:00:00Z"
        "@monthly"              || "2026-02-01T00:00:00Z"
    }

    def "both day fields restricted: a day matches when EITHER matches (Vixie OR rule)"() {
        expect: "the 13th OR any Friday — Friday Jan 2 comes first"
        computer.nextFireTime("0 0 13 * FRI", "UTC", NEW_YEAR) ==
                Optional.of(Instant.parse("2026-01-02T00:00:00Z"))

        and: "after that Friday the next match is Friday Jan 9, then the 13th (a Tuesday)"
        computer.nextFireTime("0 0 13 * FRI", "UTC", Instant.parse("2026-01-09T00:00:00Z")) ==
                Optional.of(Instant.parse("2026-01-13T00:00:00Z"))
    }

    def "a day field starting with '*' is unrestricted: both must match (AND)"() {
        expect: "day in {1,11,21,31} AND Monday — first is 2026-05-11"
        computer.nextFireTime("0 0 */10 * MON", "UTC", NEW_YEAR) ==
                Optional.of(Instant.parse("2026-05-11T00:00:00Z"))
    }

    def "computes in the job's zone"() {
        expect: "07:00 New York (EST, UTC-5) is 12:00Z"
        computer.nextFireTime("0 7 * * MON-FRI", "America/New_York", NEW_YEAR) ==
                Optional.of(Instant.parse("2026-01-01T12:00:00Z"))
    }

    // --- DST, America/New_York 2026: spring forward Mar 8 02:00 EST -> 03:00 EDT;
    //     fall back Nov 1 02:00 EDT -> 01:00 EST ---

    @Unroll
    def "DST: '#expr' after #after fires at #expected (#why)"() {
        expect:
        computer.nextFireTime(expr, "America/New_York", Instant.parse(after)) ==
                Optional.of(Instant.parse(expected))

        where:
        expr           | after                  || expected               | why
        "30 2 * * *"   | "2026-03-08T05:00:00Z" || "2026-03-08T07:00:00Z" | "02:30 does not exist; fires at 03:00 EDT"
        "30 2 * * *"   | "2026-03-08T07:00:00Z" || "2026-03-09T06:30:00Z" | "next day back to 02:30 EDT"
        "*/15 * * * *" | "2026-03-08T06:45:00Z" || "2026-03-08T07:00:00Z" | "gap minutes collapse to one fire at 03:00"
        "*/15 * * * *" | "2026-03-08T07:00:00Z" || "2026-03-08T07:15:00Z" | "then resumes at 03:15 EDT"
        "0 9 * * *"    | "2026-03-07T15:00:00Z" || "2026-03-08T13:00:00Z" | "09:00 EDT on the change day"
        "30 1 * * *"   | "2026-11-01T04:00:00Z" || "2026-11-01T05:30:00Z" | "repeated 01:30 fires at the first (EDT) occurrence"
        "30 1 * * *"   | "2026-11-01T05:30:00Z" || "2026-11-02T06:30:00Z" | "and not again at 01:30 EST"
        "30 1 * * *"   | "2026-11-01T06:10:00Z" || "2026-11-02T06:30:00Z" | "inside the repeated hour the earlier 01:30 already passed"
        "0 * * * *"    | "2026-11-01T05:00:00Z" || "2026-11-01T07:00:00Z" | "hourly fires once for the repeated 01:00"
    }

    @Unroll
    def "parse rejects '#expr' with a clear message"() {
        when:
        computer.parse(expr)

        then:
        def e = thrown(IllegalArgumentException)
        e.message.startsWith("Invalid cron expression")
        e.message.contains(fragment)

        where:
        expr                 || fragment
        ""                   || "empty"
        "* * * *"            || "expected 5 fields"
        "* * * * * *"        || "expected 5 fields"
        "60 * * * *"         || "minute value 60 is out of range"
        "* 24 * * *"         || "hour value 24"
        "* * 0 * *"          || "day-of-month value 0"
        "* * 32 * *"         || "day-of-month value 32"
        "* * * 13 *"         || "month value 13"
        "* * * * 8"          || "day-of-week value 8"
        "*/0 * * * *"        || "step must be positive"
        "5-1 * * * *"        || "start after its end"
        "? * * * *"          || "'?' is only allowed"
        "abc * * * *"        || "invalid minute value 'abc'"
        "* * * FOO *"        || "invalid month value 'FOO'"
        "* * * * MON-FOO"    || "invalid day-of-week value 'FOO'"
        "1,,2 * * * *"       || "empty list element"
        "1-2-3 * * * *"      || "malformed minute range"
        "@reboot"            || "unknown macro"
        "0 7 * * MON-FRI/x"  || "invalid day-of-week step"
    }

    def "validate rejects an unknown time zone"() {
        when:
        computer.validate("0 9 * * *", "Mars/Olympus")

        then:
        def e = thrown(IllegalArgumentException)
        e.message.contains("Invalid time zone 'Mars/Olympus'")
    }

    def "nextFireTime stays lenient: invalid input returns empty (and logs WARN)"() {
        expect:
        computer.nextFireTime("99 99 99 99 99", "UTC").isEmpty()
        computer.nextFireTime("0 9 * * *", "Mars/Olympus").isEmpty()
    }

    def "an expression that can never fire returns empty"() {
        expect:
        computer.nextFireTime("0 0 30 2 *", "UTC", NEW_YEAR).isEmpty()
    }

    def "matches checks every field"() {
        given:
        def expr = computer.parse("0 9 * * MON-FRI")

        expect: "2026-03-18 is a Wednesday"
        expr.matches(LocalDateTime.of(2026, 3, 18, 9, 0))
        !expr.matches(LocalDateTime.of(2026, 3, 18, 10, 0))
        !expr.matches(LocalDateTime.of(2026, 3, 21, 9, 0))   // Saturday
        expr.matches(ZonedDateTime.of(2026, 3, 18, 9, 0, 0, 0, ZoneId.of("UTC")))
    }

    def "isValid never throws"() {
        expect:
        CronExpression.isValid("*/5 * * * *")
        !CronExpression.isValid("nope")
        !CronExpression.isValid(null)
    }
}
