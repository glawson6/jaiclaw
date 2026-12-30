package io.jaiclaw.calendar.recurrence;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Minimal iCalendar (RFC 5545) RRULE support for recurring reminders.
 *
 * <p>Supported parts:
 * <ul>
 *   <li>{@code FREQ=DAILY|WEEKLY|MONTHLY|YEARLY} (required)</li>
 *   <li>{@code INTERVAL=n} (default 1)</li>
 *   <li>{@code BYDAY=MO,TU,...} — only with {@code FREQ=WEEKLY}, plain weekdays only
 *       (no ordinal prefixes such as {@code 1MO} or {@code -1FR})</li>
 *   <li>{@code COUNT=n} — total occurrences including the first one (DTSTART)</li>
 *   <li>{@code UNTIL=} — {@code yyyyMMdd'T'HHmmss'Z'}, {@code yyyyMMdd'T'HHmmss} (in the rule's
 *       zone), {@code yyyyMMdd} (inclusive: end of that day in the rule's zone), or an ISO-8601
 *       instant</li>
 *   <li>{@code WKST=MO} (the only accepted week start); an optional {@code RRULE:} prefix</li>
 * </ul>
 *
 * <p>Limits (anything else is rejected with {@link IllegalArgumentException} at parse time):
 * no {@code BYMONTHDAY}, {@code BYMONTH}, {@code BYSETPOS}, {@code BYHOUR}/{@code BYMINUTE}/
 * {@code BYSECOND}, {@code BYWEEKNO}, {@code BYYEARDAY}, no {@code SECONDLY}/{@code MINUTELY}/
 * {@code HOURLY}, no EXDATE/RDATE. MONTHLY and YEARLY repeat on DTSTART's day-of-month (and
 * month); months/years where that date does not exist (e.g. the 31st, Feb 29) are skipped,
 * as RFC 5545 requires. The occurrence time of day is DTSTART's local time in the rule's zone,
 * so the wall-clock time is kept across DST changes.
 */
public final class RecurrenceRule {

    /** Upper bound on generated candidates when searching for the next occurrence. */
    private static final int MAX_ITERATIONS = 200_000;

    private static final DateTimeFormatter UNTIL_UTC = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");
    private static final DateTimeFormatter UNTIL_LOCAL = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss");
    private static final DateTimeFormatter UNTIL_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    public enum Frequency { DAILY, WEEKLY, MONTHLY, YEARLY }

    private final String source;
    private final Frequency frequency;
    private final int interval;
    private final Set<DayOfWeek> byDay;
    private final Integer count;
    private final String untilRaw;

    private RecurrenceRule(String source, Frequency frequency, int interval, Set<DayOfWeek> byDay,
                           Integer count, String untilRaw) {
        this.source = source;
        this.frequency = frequency;
        this.interval = interval;
        this.byDay = byDay;
        this.count = count;
        this.untilRaw = untilRaw;
    }

    /** Parses an RRULE, rejecting unsupported parts with {@link IllegalArgumentException}. */
    public static RecurrenceRule parse(String rrule) {
        if (rrule == null || rrule.isBlank()) {
            throw new IllegalArgumentException("Recurrence rule is empty");
        }
        String body = rrule.trim();
        if (body.regionMatches(true, 0, "RRULE:", 0, 6)) {
            body = body.substring(6);
        }
        Frequency frequency = null;
        int interval = 1;
        Set<DayOfWeek> byDay = EnumSet.noneOf(DayOfWeek.class);
        Integer count = null;
        String until = null;

        for (String part : body.split(";")) {
            if (part.isBlank()) continue;
            int eq = part.indexOf('=');
            if (eq <= 0) {
                throw new IllegalArgumentException("Invalid RRULE part '" + part + "' in: " + rrule);
            }
            String key = part.substring(0, eq).trim().toUpperCase(Locale.ROOT);
            String value = part.substring(eq + 1).trim();
            switch (key) {
                case "FREQ" -> {
                    try {
                        frequency = Frequency.valueOf(value.toUpperCase(Locale.ROOT));
                    } catch (IllegalArgumentException e) {
                        throw new IllegalArgumentException("Unsupported RRULE FREQ '" + value
                                + "' (supported: DAILY, WEEKLY, MONTHLY, YEARLY)");
                    }
                }
                case "INTERVAL" -> {
                    interval = parsePositiveInt(key, value);
                }
                case "COUNT" -> count = parsePositiveInt(key, value);
                case "UNTIL" -> until = value;
                case "BYDAY" -> {
                    for (String day : value.split(",")) {
                        byDay.add(parseDay(day.trim()));
                    }
                }
                case "WKST" -> {
                    if (!"MO".equalsIgnoreCase(value)) {
                        throw new IllegalArgumentException("Unsupported RRULE WKST '" + value + "' (only MO)");
                    }
                }
                default -> throw new IllegalArgumentException("Unsupported RRULE part '" + key
                        + "' (supported: FREQ, INTERVAL, BYDAY, COUNT, UNTIL, WKST=MO)");
            }
        }
        if (frequency == null) {
            throw new IllegalArgumentException("RRULE is missing FREQ: " + rrule);
        }
        if (!byDay.isEmpty() && frequency != Frequency.WEEKLY) {
            throw new IllegalArgumentException("RRULE BYDAY is only supported with FREQ=WEEKLY");
        }
        RecurrenceRule rule = new RecurrenceRule(rrule.trim(), frequency, interval,
                byDay.isEmpty() ? Set.of() : EnumSet.copyOf(byDay), count, until);
        if (until != null) {
            rule.untilInstant(ZoneOffset.UTC); // validate the format eagerly
        }
        return rule;
    }

    /** True when the string parses as a supported RRULE. */
    public static boolean isValid(String rrule) {
        try {
            parse(rrule);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * The first occurrence strictly after {@code after}, together with its 1-based index in
     * the series that starts at {@code dtstart} (DTSTART is occurrence 1). Empty when the
     * series has ended (COUNT or UNTIL).
     */
    public Optional<Occurrence> nextAfter(Instant dtstart, Instant after, ZoneId zone) {
        ZoneId z = zone != null ? zone : ZoneOffset.UTC;
        ZonedDateTime start = dtstart.atZone(z);
        Instant until = untilRaw != null ? untilInstant(z) : null;

        int index = 1; // DTSTART
        if (start.toInstant().isAfter(after)) {
            return within(start.toInstant(), index, until);
        }
        OccurrenceIterator it = new OccurrenceIterator(start);
        for (int i = 0; i < MAX_ITERATIONS; i++) {
            ZonedDateTime candidate = it.next();
            index++;
            if (count != null && index > count) {
                return Optional.empty();
            }
            if (until != null && candidate.toInstant().isAfter(until)) {
                return Optional.empty();
            }
            if (candidate.toInstant().isAfter(after)) {
                return Optional.of(new Occurrence(candidate.toInstant(), index));
            }
        }
        return Optional.empty();
    }

    /** Convenience: just the next instant. */
    public Optional<Instant> nextInstantAfter(Instant dtstart, Instant after, ZoneId zone) {
        return nextAfter(dtstart, after, zone).map(Occurrence::at);
    }

    private Optional<Occurrence> within(Instant at, int index, Instant until) {
        if (count != null && index > count) return Optional.empty();
        if (until != null && at.isAfter(until)) return Optional.empty();
        return Optional.of(new Occurrence(at, index));
    }

    public Frequency frequency() { return frequency; }
    public int interval() { return interval; }
    public Set<DayOfWeek> byDay() { return byDay; }
    public Integer count() { return count; }

    @Override
    public String toString() {
        return source;
    }

    /** One occurrence of the series. */
    public record Occurrence(Instant at, int index) {}

    // --- internals ---

    /** Generates the occurrences after DTSTART, in order. */
    private final class OccurrenceIterator {
        private final ZonedDateTime start;
        private final ZoneId zone;
        private int step = 0;
        // weekly BYDAY state
        private final List<DayOfWeek> sortedDays;
        private LocalDate weekStart;
        private int dayCursor;

        OccurrenceIterator(ZonedDateTime start) {
            this.start = start;
            this.zone = start.getZone();
            this.sortedDays = new ArrayList<>(new TreeSet<>(byDay));
            this.weekStart = start.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            this.dayCursor = 0;
        }

        ZonedDateTime next() {
            return switch (frequency) {
                case DAILY -> at(start.toLocalDate().plusDays((long) ++step * interval));
                case WEEKLY -> sortedDays.isEmpty()
                        ? at(start.toLocalDate().plusWeeks((long) ++step * interval))
                        : nextByDay();
                case MONTHLY -> nextValid(true);
                case YEARLY -> nextValid(false);
            };
        }

        private ZonedDateTime nextByDay() {
            while (true) {
                if (dayCursor >= sortedDays.size()) {
                    weekStart = weekStart.plusWeeks(interval);
                    dayCursor = 0;
                }
                LocalDate date = weekStart.with(TemporalAdjusters.nextOrSame(sortedDays.get(dayCursor++)));
                ZonedDateTime candidate = at(date);
                if (candidate.isAfter(start)) {
                    return candidate;
                }
            }
        }

        /** Monthly/yearly: skip months/years where DTSTART's day (or Feb 29) does not exist. */
        private ZonedDateTime nextValid(boolean monthly) {
            LocalDate base = start.toLocalDate();
            for (int guard = 0; guard < 10_000; guard++) {
                long k = (long) ++step * interval;
                LocalDate date = monthly ? base.plusMonths(k) : base.plusYears(k);
                if (date.getDayOfMonth() == base.getDayOfMonth()) {
                    return at(date);
                }
            }
            throw new IllegalStateException("No valid occurrence found for " + source);
        }

        private ZonedDateTime at(LocalDate date) {
            return ZonedDateTime.of(LocalDateTime.of(date, start.toLocalTime()), zone);
        }
    }

    private Instant untilInstant(ZoneId zone) {
        String v = untilRaw.trim();
        try {
            if (v.length() == 16 && v.endsWith("Z")) {
                return LocalDateTime.parse(v, UNTIL_UTC).toInstant(ZoneOffset.UTC);
            }
            if (v.length() == 15 && v.charAt(8) == 'T') {
                return LocalDateTime.parse(v, UNTIL_LOCAL).atZone(zone).toInstant();
            }
            if (v.length() == 8) {
                // A DATE value is inclusive: the whole day counts.
                return LocalDate.parse(v, UNTIL_DATE).plusDays(1).atStartOfDay(zone).toInstant().minusNanos(1);
            }
            return Instant.parse(v);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid RRULE UNTIL '" + untilRaw
                    + "' (use yyyyMMdd, yyyyMMddTHHmmssZ or an ISO-8601 instant)");
        }
    }

    private static int parsePositiveInt(String key, String value) {
        try {
            int n = Integer.parseInt(value);
            if (n < 1) throw new NumberFormatException();
            return n;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("RRULE " + key + " must be a positive integer, got '" + value + "'");
        }
    }

    private static DayOfWeek parseDay(String day) {
        return switch (day.toUpperCase(Locale.ROOT)) {
            case "MO" -> DayOfWeek.MONDAY;
            case "TU" -> DayOfWeek.TUESDAY;
            case "WE" -> DayOfWeek.WEDNESDAY;
            case "TH" -> DayOfWeek.THURSDAY;
            case "FR" -> DayOfWeek.FRIDAY;
            case "SA" -> DayOfWeek.SATURDAY;
            case "SU" -> DayOfWeek.SUNDAY;
            default -> throw new IllegalArgumentException("Unsupported RRULE BYDAY value '" + day
                    + "' (plain MO..SU only; ordinal forms like 1MO are not supported)");
        };
    }
}
