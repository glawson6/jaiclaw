package io.jaiclaw.cron;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;

/**
 * Parses standard 5-field cron expressions and computes next fire times.
 * See {@link CronExpression} for the supported syntax, day-of-month/day-of-week semantics and
 * DST handling.
 *
 * <p>The {@code nextFireTime} methods are lenient: an invalid expression or zone logs a WARN and
 * returns {@link Optional#empty()}. Use {@link #parse(String)} / {@link #validate(String, String)}
 * when invalid input should be rejected.
 */
public class CronScheduleComputer {

    private static final Logger log = LoggerFactory.getLogger(CronScheduleComputer.class);

    /**
     * Parses and validates an expression.
     *
     * @throws IllegalArgumentException when the expression is invalid
     */
    public CronExpression parse(String cronExpression) {
        return CronExpression.parse(cronExpression);
    }

    /**
     * Validates both the expression and the time zone.
     *
     * @throws IllegalArgumentException with a descriptive message when either is invalid
     */
    public CronExpression validate(String cronExpression, String timezone) {
        CronExpression expression = CronExpression.parse(cronExpression);
        toZone(timezone);
        return expression;
    }

    public Optional<Instant> nextFireTime(String cronExpression, String timezone) {
        return nextFireTime(cronExpression, timezone, Instant.now());
    }

    public Optional<Instant> nextFireTime(String cronExpression, String timezone, Instant after) {
        try {
            return CronExpression.parse(cronExpression).next(after, toZone(timezone));
        } catch (IllegalArgumentException e) {
            log.warn("Cannot compute next fire time: {}", e.getMessage());
            return Optional.empty();
        }
    }

    static ZoneId toZone(String timezone) {
        if (timezone == null || timezone.isBlank()) return ZoneId.of("UTC");
        try {
            return ZoneId.of(timezone);
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("Invalid time zone '" + timezone + "': " + e.getMessage(), e);
        }
    }
}
