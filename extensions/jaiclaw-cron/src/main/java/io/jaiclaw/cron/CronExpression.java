package io.jaiclaw.cron;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneRules;
import java.util.BitSet;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * An immutable, parsed 5-field cron expression: {@code minute hour day-of-month month day-of-week}.
 *
 * <p>Syntax per field:
 * <ul>
 *   <li>{@code *} — every value; {@code ?} — same as {@code *} (day-of-month / day-of-week only)</li>
 *   <li>{@code 5} — a single value; {@code 1-5} — an inclusive range; {@code 1,15,30} — a list</li>
 *   <li>{@code *}{@code /15}, {@code 0-30/10}, {@code 5/15} — steps (a bare start runs to the field maximum)</li>
 *   <li>Month names {@code JAN}–{@code DEC} and day names {@code SUN}–{@code SAT}, case-insensitive</li>
 *   <li>Day-of-week {@code 0} and {@code 7} both mean Sunday</li>
 *   <li>Macros {@code @yearly}/{@code @annually}, {@code @monthly}, {@code @weekly},
 *       {@code @daily}/{@code @midnight}, {@code @hourly}</li>
 * </ul>
 *
 * <p>Day matching follows Vixie cron: when both day-of-month and day-of-week are restricted
 * (neither starts with {@code *} or {@code ?}) a day matches if <em>either</em> field matches;
 * otherwise both must match.
 *
 * <p>Next-fire computation runs field by field on local date-times in the requested zone:
 * <ul>
 *   <li><b>DST gap</b> (spring forward): a matching local time that does not exist fires at the
 *       first valid instant after the gap (the transition instant) — once, even if several
 *       matching local times fall in the gap.</li>
 *   <li><b>DST overlap</b> (fall back): a local time that occurs twice fires once, at the earlier
 *       offset.</li>
 * </ul>
 */
public final class CronExpression {

    /** Upper bound on how far ahead {@link #next} searches (covers Feb 29 schedules). */
    private static final int MAX_YEARS_AHEAD = 30;

    private static final Map<String, Integer> MONTH_NAMES = Map.ofEntries(
            Map.entry("JAN", 1), Map.entry("FEB", 2), Map.entry("MAR", 3), Map.entry("APR", 4),
            Map.entry("MAY", 5), Map.entry("JUN", 6), Map.entry("JUL", 7), Map.entry("AUG", 8),
            Map.entry("SEP", 9), Map.entry("OCT", 10), Map.entry("NOV", 11), Map.entry("DEC", 12));

    private static final Map<String, Integer> DAY_NAMES = Map.of(
            "SUN", 0, "MON", 1, "TUE", 2, "WED", 3, "THU", 4, "FRI", 5, "SAT", 6);

    private static final Map<String, String> MACROS = Map.of(
            "@yearly", "0 0 1 1 *",
            "@annually", "0 0 1 1 *",
            "@monthly", "0 0 1 * *",
            "@weekly", "0 0 * * 0",
            "@daily", "0 0 * * *",
            "@midnight", "0 0 * * *",
            "@hourly", "0 * * * *");

    private final String expression;
    private final BitSet minutes;
    private final BitSet hours;
    private final BitSet daysOfMonth;
    private final BitSet months;
    private final BitSet daysOfWeek;
    private final boolean domRestricted;
    private final boolean dowRestricted;

    private CronExpression(String expression, BitSet minutes, BitSet hours, BitSet daysOfMonth,
                           BitSet months, BitSet daysOfWeek, boolean domRestricted, boolean dowRestricted) {
        this.expression = expression;
        this.minutes = minutes;
        this.hours = hours;
        this.daysOfMonth = daysOfMonth;
        this.months = months;
        this.daysOfWeek = daysOfWeek;
        this.domRestricted = domRestricted;
        this.dowRestricted = dowRestricted;
    }

    /**
     * Parses a cron expression.
     *
     * @throws IllegalArgumentException with a message naming the offending field when the
     *                                  expression is invalid
     */
    public static CronExpression parse(String expression) {
        if (expression == null || expression.isBlank()) {
            throw new IllegalArgumentException("Invalid cron expression: expression is empty");
        }
        String trimmed = expression.trim();
        String source = trimmed;
        if (trimmed.startsWith("@")) {
            source = MACROS.get(trimmed.toLowerCase(Locale.ROOT));
            if (source == null) {
                throw new IllegalArgumentException("Invalid cron expression '" + expression
                        + "': unknown macro (supported: " + String.join(", ", MACROS.keySet()) + ")");
            }
        }
        String[] parts = source.split("\\s+");
        if (parts.length != 5) {
            throw new IllegalArgumentException("Invalid cron expression '" + expression
                    + "': expected 5 fields (minute hour day-of-month month day-of-week), got " + parts.length);
        }
        try {
            BitSet min = parseField(parts[0], Field.MINUTE);
            BitSet hr = parseField(parts[1], Field.HOUR);
            BitSet dom = parseField(parts[2], Field.DAY_OF_MONTH);
            BitSet mon = parseField(parts[3], Field.MONTH);
            BitSet dow = parseField(parts[4], Field.DAY_OF_WEEK);
            // Sunday may be written 0 or 7 — fold 7 onto 0.
            if (dow.get(7)) {
                dow.set(0);
                dow.clear(7);
            }
            return new CronExpression(trimmed, min, hr, dom, mon, dow,
                    isRestricted(parts[2]), isRestricted(parts[4]));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid cron expression '" + expression + "': " + e.getMessage(), e);
        }
    }

    /** Returns true when {@code expression} parses; never throws. */
    public static boolean isValid(String expression) {
        try {
            parse(expression);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public String expression() {
        return expression;
    }

    /** True when the local date-time (seconds ignored) matches every field. */
    public boolean matches(LocalDateTime dateTime) {
        return minutes.get(dateTime.getMinute())
                && hours.get(dateTime.getHour())
                && months.get(dateTime.getMonthValue())
                && dayMatches(dateTime.toLocalDate());
    }

    /** True when the zoned date-time, read in its own zone, matches every field. */
    public boolean matches(ZonedDateTime dateTime) {
        return matches(dateTime.toLocalDateTime());
    }

    /**
     * The first fire time strictly after {@code after}, evaluated in {@code zone}.
     *
     * @return empty when no matching time exists within {@value #MAX_YEARS_AHEAD} years
     *         (for example {@code 0 0 30 2 *})
     */
    public Optional<Instant> next(Instant after, ZoneId zone) {
        ZoneRules rules = zone.getRules();
        LocalDateTime t = LocalDateTime.ofInstant(after, zone).truncatedTo(ChronoUnit.MINUTES).plusMinutes(1);
        int yearLimit = t.getYear() + MAX_YEARS_AHEAD;

        while (t.getYear() <= yearLimit) {
            if (!months.get(t.getMonthValue())) {
                t = t.toLocalDate().withDayOfMonth(1).plusMonths(1).atStartOfDay();
                continue;
            }
            if (!dayMatches(t.toLocalDate())) {
                t = t.toLocalDate().plusDays(1).atStartOfDay();
                continue;
            }
            int hour = hours.nextSetBit(t.getHour());
            if (hour < 0) {
                t = t.toLocalDate().plusDays(1).atStartOfDay();
                continue;
            }
            if (hour != t.getHour()) {
                t = t.withHour(hour).withMinute(0);
            }
            int minute = minutes.nextSetBit(t.getMinute());
            if (minute < 0) {
                t = t.truncatedTo(ChronoUnit.HOURS).plusHours(1);
                continue;
            }
            t = t.withMinute(minute);

            Instant candidate = resolve(t, zone, rules);
            if (candidate.isAfter(after)) {
                return Optional.of(candidate);
            }
            // The local time resolved to an instant at or before 'after' — the earlier occurrence
            // of an overlapped local time, or a gap time already covered. Keep scanning.
            t = t.plusMinutes(1);
        }
        return Optional.empty();
    }

    private static Instant resolve(LocalDateTime local, ZoneId zone, ZoneRules rules) {
        if (rules.getValidOffsets(local).isEmpty()) {
            // DST gap: the local time does not exist. Fire at the first valid instant after it.
            ZoneOffsetTransition gap = rules.getTransition(local);
            return gap.getInstant();
        }
        // Normal or overlap: atZone picks the earlier offset for an overlap — fire once.
        return local.atZone(zone).toInstant();
    }

    private boolean dayMatches(LocalDate date) {
        boolean dom = daysOfMonth.get(date.getDayOfMonth());
        boolean dow = daysOfWeek.get(toCronDow(date.getDayOfWeek()));
        if (domRestricted && dowRestricted) {
            return dom || dow;
        }
        return dom && dow;
    }

    private static int toCronDow(DayOfWeek dayOfWeek) {
        return dayOfWeek.getValue() % 7; // MONDAY=1 ... SUNDAY=7 -> 0
    }

    private static boolean isRestricted(String field) {
        return !(field.startsWith("*") || field.startsWith("?"));
    }

    // --- field parsing ---

    private enum Field {
        MINUTE("minute", 0, 59, null),
        HOUR("hour", 0, 23, null),
        DAY_OF_MONTH("day-of-month", 1, 31, null),
        MONTH("month", 1, 12, MONTH_NAMES),
        DAY_OF_WEEK("day-of-week", 0, 7, DAY_NAMES);

        final String label;
        final int min;
        final int max;
        final Map<String, Integer> names;

        Field(String label, int min, int max, Map<String, Integer> names) {
            this.label = label;
            this.min = min;
            this.max = max;
            this.names = names;
        }

        boolean allowsQuestionMark() {
            return this == DAY_OF_MONTH || this == DAY_OF_WEEK;
        }
    }

    private static BitSet parseField(String text, Field field) {
        BitSet bits = new BitSet(field.max + 1);
        for (String element : text.split(",", -1)) {
            if (element.isEmpty()) {
                throw new IllegalArgumentException(field.label + " field '" + text + "' has an empty list element");
            }
            parseElement(element, field, bits, text);
        }
        return bits;
    }

    private static void parseElement(String element, Field field, BitSet bits, String fieldText) {
        String rangePart = element;
        int step = 1;
        int slash = element.indexOf('/');
        if (slash >= 0) {
            rangePart = element.substring(0, slash);
            String stepText = element.substring(slash + 1);
            step = parseNumber(stepText, field, "step");
            if (step <= 0) {
                throw new IllegalArgumentException(field.label + " step must be positive in '" + fieldText + "'");
            }
        }

        int start;
        int end;
        if (rangePart.equals("*") || rangePart.equals("?")) {
            if (rangePart.equals("?") && !field.allowsQuestionMark()) {
                throw new IllegalArgumentException("'?' is only allowed in day-of-month or day-of-week, not "
                        + field.label);
            }
            start = field.min;
            end = field == Field.DAY_OF_WEEK ? 6 : field.max;
        } else if (rangePart.indexOf('-') > 0) {
            String[] bounds = rangePart.split("-", -1);
            if (bounds.length != 2) {
                throw new IllegalArgumentException("malformed " + field.label + " range '" + rangePart + "'");
            }
            start = parseValue(bounds[0], field);
            end = parseValue(bounds[1], field);
            if (field == Field.DAY_OF_WEEK && end == 0 && start > 0) {
                end = 7; // "FRI-SUN" — Sunday closing a range means 7
            }
            if (start > end) {
                throw new IllegalArgumentException(field.label + " range '" + rangePart
                        + "' has its start after its end");
            }
        } else {
            start = parseValue(rangePart, field);
            // "5/15" means "from 5 to the maximum, every 15"
            end = slash >= 0 ? (field == Field.DAY_OF_WEEK ? 6 : field.max) : start;
        }

        for (int v = start; v <= end; v += step) {
            bits.set(v);
        }
    }

    private static int parseValue(String text, Field field) {
        if (text.isEmpty()) {
            throw new IllegalArgumentException("missing " + field.label + " value");
        }
        if (field.names != null) {
            Integer named = field.names.get(text.toUpperCase(Locale.ROOT));
            if (named != null) return named;
        }
        int value = parseNumber(text, field, "value");
        if (value < field.min || value > field.max) {
            throw new IllegalArgumentException(field.label + " value " + value + " is out of range "
                    + field.min + "-" + field.max);
        }
        return value;
    }

    private static int parseNumber(String text, Field field, String what) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            String hint = field.names != null ? " (or a name such as " + field.names.keySet().iterator().next() + ")" : "";
            throw new IllegalArgumentException("invalid " + field.label + " " + what + " '" + text
                    + "' — expected a number" + hint);
        }
    }

    @Override
    public String toString() {
        return expression;
    }
}
