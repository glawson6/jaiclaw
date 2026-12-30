package io.jaiclaw.calendar.recurrence

import spock.lang.Specification
import spock.lang.Unroll

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class RecurrenceRuleSpec extends Specification {

    static final ZoneId UTC = ZoneOffset.UTC

    @Unroll
    def "next after #after for '#rule' from #dtstart is #expected"() {
        expect:
        RecurrenceRule.parse(rule)
                .nextInstantAfter(Instant.parse(dtstart), Instant.parse(after), UTC)
                .orElse(null) == (expected ? Instant.parse(expected) : null)

        where:
        rule                                     | dtstart                | after                  || expected
        'FREQ=DAILY'                             | '2026-01-01T09:00:00Z' | '2026-01-01T09:00:00Z' || '2026-01-02T09:00:00Z'
        'FREQ=DAILY;INTERVAL=3'                  | '2026-01-01T09:00:00Z' | '2026-01-01T09:00:00Z' || '2026-01-04T09:00:00Z'
        'FREQ=DAILY'                             | '2026-01-01T09:00:00Z' | '2026-01-10T10:00:00Z' || '2026-01-11T09:00:00Z'
        'FREQ=DAILY'                             | '2026-01-05T09:00:00Z' | '2026-01-01T00:00:00Z' || '2026-01-05T09:00:00Z'
        'RRULE:FREQ=WEEKLY'                      | '2026-01-01T09:00:00Z' | '2026-01-01T09:00:00Z' || '2026-01-08T09:00:00Z'
        'FREQ=WEEKLY;INTERVAL=2'                 | '2026-01-01T09:00:00Z' | '2026-01-01T09:00:00Z' || '2026-01-15T09:00:00Z'
        // 2026-01-05 is a Monday
        'FREQ=WEEKLY;BYDAY=MO,WE,FR'             | '2026-01-05T09:00:00Z' | '2026-01-05T09:00:00Z' || '2026-01-07T09:00:00Z'
        'FREQ=WEEKLY;BYDAY=MO,WE,FR'             | '2026-01-05T09:00:00Z' | '2026-01-09T09:00:00Z' || '2026-01-12T09:00:00Z'
        'FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,FR'     | '2026-01-05T09:00:00Z' | '2026-01-09T09:00:00Z' || '2026-01-19T09:00:00Z'
        'FREQ=WEEKLY;BYDAY=TU'                   | '2026-01-05T09:00:00Z' | '2026-01-05T09:00:00Z' || '2026-01-06T09:00:00Z'
        'FREQ=MONTHLY'                           | '2026-01-15T09:00:00Z' | '2026-01-15T09:00:00Z' || '2026-02-15T09:00:00Z'
        // the 31st does not exist in Feb/Apr — those months are skipped (RFC 5545)
        'FREQ=MONTHLY'                           | '2026-01-31T09:00:00Z' | '2026-01-31T09:00:00Z' || '2026-03-31T09:00:00Z'
        'FREQ=MONTHLY'                           | '2026-01-31T09:00:00Z' | '2026-03-31T09:00:00Z' || '2026-05-31T09:00:00Z'
        'FREQ=MONTHLY;INTERVAL=3'                | '2026-01-10T09:00:00Z' | '2026-01-10T09:00:00Z' || '2026-04-10T09:00:00Z'
        'FREQ=YEARLY'                            | '2026-03-01T09:00:00Z' | '2026-03-01T09:00:00Z' || '2027-03-01T09:00:00Z'
        'FREQ=YEARLY'                            | '2024-02-29T09:00:00Z' | '2024-02-29T09:00:00Z' || '2028-02-29T09:00:00Z'
        'FREQ=DAILY;COUNT=3'                     | '2026-01-01T09:00:00Z' | '2026-01-02T09:00:00Z' || '2026-01-03T09:00:00Z'
        'FREQ=DAILY;COUNT=3'                     | '2026-01-01T09:00:00Z' | '2026-01-03T09:00:00Z' || null
        'FREQ=DAILY;COUNT=1'                     | '2026-01-01T09:00:00Z' | '2026-01-01T09:00:00Z' || null
        'FREQ=DAILY;UNTIL=20260103T090000Z'      | '2026-01-01T09:00:00Z' | '2026-01-02T09:00:00Z' || '2026-01-03T09:00:00Z'
        'FREQ=DAILY;UNTIL=20260103T085959Z'      | '2026-01-01T09:00:00Z' | '2026-01-02T09:00:00Z' || null
        'FREQ=DAILY;UNTIL=20260103'              | '2026-01-01T09:00:00Z' | '2026-01-02T09:00:00Z' || '2026-01-03T09:00:00Z'
        'FREQ=DAILY;UNTIL=2026-01-02T12:00:00Z'  | '2026-01-01T09:00:00Z' | '2026-01-02T09:00:00Z' || null
    }

    def "occurrence index counts DTSTART as 1"() {
        when:
        def occ = RecurrenceRule.parse('FREQ=WEEKLY;BYDAY=MO,WE,FR')
                .nextAfter(Instant.parse('2026-01-05T09:00:00Z'), Instant.parse('2026-01-12T08:00:00Z'), UTC).get()

        then:
        occ.at() == Instant.parse('2026-01-12T09:00:00Z')
        occ.index() == 4 // MO 5th (1), WE 7th (2), FR 9th (3), MO 12th (4)
    }

    def "wall-clock time is kept across a DST change in the rule's zone"() {
        given: "09:00 New York, the day before DST starts (2026-03-08)"
        def zone = ZoneId.of('America/New_York')
        def dtstart = Instant.parse('2026-03-07T14:00:00Z') // 09:00 EST

        when:
        def next = RecurrenceRule.parse('FREQ=DAILY').nextInstantAfter(dtstart, dtstart, zone).get()

        then: "still 09:00 local, now EDT (UTC-4)"
        next == Instant.parse('2026-03-08T13:00:00Z')
    }

    @Unroll
    def "rejects unsupported rule '#rule'"() {
        when:
        RecurrenceRule.parse(rule)

        then:
        def e = thrown(IllegalArgumentException)
        e.message.contains(fragment)

        where:
        rule                               || fragment
        ''                                 || 'empty'
        'INTERVAL=2'                       || 'missing FREQ'
        'FREQ=HOURLY'                      || 'FREQ'
        'FREQ=MONTHLY;BYDAY=MO'            || 'BYDAY'
        'FREQ=WEEKLY;BYDAY=1MO'            || 'ordinal'
        'FREQ=MONTHLY;BYMONTHDAY=15'       || 'BYMONTHDAY'
        'FREQ=DAILY;INTERVAL=0'            || 'positive'
        'FREQ=DAILY;UNTIL=tomorrow'        || 'UNTIL'
        'FREQ=WEEKLY;WKST=SU'              || 'WKST'
    }

    def "isValid"() {
        expect:
        RecurrenceRule.isValid('FREQ=WEEKLY;BYDAY=MO')
        !RecurrenceRule.isValid('FREQ=SECONDLY')
    }
}
