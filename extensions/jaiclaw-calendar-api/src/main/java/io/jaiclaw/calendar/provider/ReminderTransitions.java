package io.jaiclaw.calendar.provider;

import io.jaiclaw.calendar.model.Reminder;
import io.jaiclaw.calendar.model.ReminderStatus;
import io.jaiclaw.calendar.recurrence.RecurrenceRule;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The reminder state machine as pure functions, shared by every {@link ReminderProvider}
 * implementation so in-memory, Redis and remote backends behave identically. Providers own
 * storage and atomicity; these methods only compute the next value.
 */
public final class ReminderTransitions {

    /** Metadata keys with this prefix hold recurrence bookkeeping and cannot be set by callers. */
    static final String RRULE_META_PREFIX = "rrule.";

    private ReminderTransitions() {}

    /** Normalizes a new reminder: id, PENDING, timestamps, recurrence bookkeeping. */
    public static Reminder prepareNew(Reminder draft, Instant now) {
        if (draft.fireAt() == null) {
            throw new IllegalArgumentException("Reminder fireAt is required");
        }
        String id = draft.id() == null || draft.id().isBlank() ? UUID.randomUUID().toString() : draft.id();
        Reminder.Builder b = draft.toBuilder()
                .id(id)
                .status(draft.status() == null || draft.status() == ReminderStatus.PENDING
                        ? ReminderStatus.PENDING : draft.status())
                .createdAt(draft.createdAt() != null ? draft.createdAt() : now)
                .updatedAt(now);
        if (draft.isRecurring()) {
            RecurrenceRule.parse(draft.recurrenceRule());
            b.metadata(withRecurrenceAnchor(draft.metadata(), draft.fireAt()));
        }
        return b.build();
    }

    /**
     * Applies an update map. See {@link ReminderProvider#updateReminder} for the keys.
     * A new {@code fireAt} or {@code offsetMinutes} re-arms the reminder (PENDING, snooze
     * cleared) unless the same update cancels it.
     */
    public static Reminder applyUpdates(Reminder current, Map<String, Object> updates, Instant now) {
        Reminder.Builder b = current.toBuilder().updatedAt(now);
        boolean rearm = false;
        Instant newFireAt = current.fireAt();
        String newRule = current.recurrenceRule();
        Map<String, Object> metadata = new LinkedHashMap<>(current.metadata());
        ReminderStatus requestedStatus = null;

        for (Map.Entry<String, Object> e : updates.entrySet()) {
            Object v = e.getValue();
            switch (e.getKey()) {
                case "title" -> {
                    String title = v == null ? null : v.toString();
                    if (title == null || title.isBlank()) {
                        throw new IllegalArgumentException("Reminder title must not be blank");
                    }
                    b.title(title);
                }
                case "message" -> b.message(v == null ? null : v.toString());
                case "calendarId" -> b.calendarId(v == null ? null : v.toString());
                case "fireAt" -> {
                    newFireAt = toInstant(v, "fireAt");
                    b.fireAt(newFireAt);
                    rearm = true;
                }
                case "offsetMinutes" -> {
                    Integer offset = v == null ? null : toInt(v, "offsetMinutes");
                    if (offset != null && (offset < 0 || offset > 43200)) {
                        throw new IllegalArgumentException("offsetMinutes must be between 0 and 43200");
                    }
                    b.offsetMinutes(offset);
                    rearm = true;
                }
                case "channels" -> b.channels(toStringList(v));
                case "recurrenceRule" -> {
                    newRule = v == null || v.toString().isBlank() ? null : v.toString();
                    if (newRule != null) RecurrenceRule.parse(newRule);
                    b.recurrenceRule(newRule);
                }
                case "status" -> {
                    requestedStatus = v instanceof ReminderStatus s ? s : ReminderStatus.parse(String.valueOf(v));
                    if (requestedStatus != ReminderStatus.PENDING && requestedStatus != ReminderStatus.CANCELLED) {
                        throw new IllegalArgumentException(
                                "Reminder status can only be set to PENDING or CANCELLED, got " + requestedStatus);
                    }
                }
                case "metadata" -> {
                    // Merge: a key with a value replaces, a key set to null is removed.
                    if (v instanceof Map<?, ?> m) {
                        m.forEach((k, val) -> {
                            String key = String.valueOf(k);
                            if (key.startsWith(RRULE_META_PREFIX)) {
                                throw new IllegalArgumentException(
                                        "Reminder metadata key '" + key + "' is managed by the server");
                            }
                            if (val == null) {
                                metadata.remove(key);
                            } else {
                                metadata.put(key, val);
                            }
                        });
                    }
                }
                default -> throw new IllegalArgumentException("Unknown reminder field: " + e.getKey());
            }
        }

        if (newRule != null && (rearm || !newRule.equals(current.recurrenceRule()))) {
            // New schedule anchor: the series restarts at the (possibly new) fireAt.
            metadata.putAll(withRecurrenceAnchor(Map.of(), newFireAt));
        } else if (newRule == null) {
            metadata.remove(Reminder.META_RRULE_DTSTART);
            metadata.remove(Reminder.META_RRULE_OCCURRENCE);
        }
        b.metadata(metadata);

        if (requestedStatus == ReminderStatus.CANCELLED) {
            b.status(ReminderStatus.CANCELLED).snoozedUntil(null);
        } else if (rearm || requestedStatus == ReminderStatus.PENDING) {
            b.status(ReminderStatus.PENDING).snoozedUntil(null);
        }
        return b.build();
    }

    /**
     * Delivery claim. Only from PENDING/SNOOZED (else {@link ReminderConflictException}).
     * Recurring → next occurrence (PENDING) when the series continues; otherwise SENT.
     * The next occurrence is the first one strictly after {@code max(fireAt, at)}, so a
     * client that was down does not replay every missed occurrence.
     */
    public static Reminder markSent(Reminder current, Instant at, List<String> channels) {
        if (!current.status().isArmed()) {
            throw ReminderConflictException.alreadyClaimed(current.id(), current.status());
        }
        Map<String, Object> metadata = new LinkedHashMap<>(current.metadata());
        if (channels != null && !channels.isEmpty()) {
            metadata.put(Reminder.META_SENT_CHANNELS, List.copyOf(channels));
        }
        Reminder.Builder b = current.toBuilder().sentAt(at).updatedAt(at).snoozedUntil(null);

        if (current.isRecurring()) {
            RecurrenceRule rule = RecurrenceRule.parse(current.recurrenceRule());
            Instant dtstart = dtstart(current);
            Instant after = current.fireAt().isAfter(at) ? current.fireAt() : at;
            Optional<RecurrenceRule.Occurrence> next = rule.nextAfter(dtstart, after, zone(current));
            if (next.isPresent()) {
                metadata.put(Reminder.META_RRULE_DTSTART, dtstart.toString());
                metadata.put(Reminder.META_RRULE_OCCURRENCE, next.get().index());
                return b.status(ReminderStatus.PENDING).fireAt(next.get().at()).metadata(metadata).build();
            }
        }
        return b.status(ReminderStatus.SENT).metadata(metadata).build();
    }

    /**
     * The user saw it. ACKED, except a re-armed recurring reminder (PENDING with a
     * previous send), which stays PENDING so the series continues — only ackedAt changes.
     * Acknowledging a CANCELLED reminder records ackedAt and keeps it CANCELLED.
     */
    public static Reminder acknowledge(Reminder current, Instant at) {
        Reminder.Builder b = current.toBuilder().ackedAt(at).updatedAt(at);
        boolean recurringRearmed = current.isRecurring() && current.sentAt() != null
                && current.status() == ReminderStatus.PENDING;
        if (current.status() == ReminderStatus.CANCELLED || recurringRearmed) {
            return b.build();
        }
        return b.status(ReminderStatus.ACKED).snoozedUntil(null).build();
    }

    /** SNOOZED until {@code until}. A CANCELLED reminder cannot be snoozed. */
    public static Reminder snooze(Reminder current, Instant until, Instant now) {
        if (until == null) {
            throw new IllegalArgumentException("Snooze needs minutes or until");
        }
        if (current.status() == ReminderStatus.CANCELLED) {
            throw new IllegalArgumentException("Reminder " + current.id() + " is cancelled and cannot be snoozed");
        }
        return current.toBuilder().status(ReminderStatus.SNOOZED).snoozedUntil(until).updatedAt(now).build();
    }

    /**
     * Event moved: {@code fireAt = newStart - offset} for reminders with an offset. Returns
     * empty when nothing changes (no offset, CANCELLED, or same fireAt).
     */
    public static Optional<Reminder> rescheduleForEvent(Reminder current, Instant newEventStart, Instant now) {
        if (current.offsetMinutes() == null || current.status() == ReminderStatus.CANCELLED) {
            return Optional.empty();
        }
        Instant newFireAt = newEventStart.minusSeconds(current.offsetMinutes() * 60L);
        if (newFireAt.equals(current.fireAt())) {
            return Optional.empty();
        }
        Reminder.Builder b = current.toBuilder().fireAt(newFireAt).updatedAt(now);
        if (current.status().isArmed()) {
            b.status(ReminderStatus.PENDING).snoozedUntil(null);
        } else if (newFireAt.isAfter(now)) {
            // SENT/ACKED for the old time, but the event moved later: remind again.
            b.status(ReminderStatus.PENDING).snoozedUntil(null);
        } else {
            return Optional.of(b.build());
        }
        if (current.isRecurring()) {
            b.metadata(withRecurrenceAnchor(current.metadata(), newFireAt));
        }
        return Optional.of(b.build());
    }

    /** Event deleted / task completed: armed reminders become CANCELLED. */
    public static Optional<Reminder> cancelForEvent(Reminder current, Instant now) {
        if (!current.status().isArmed()) {
            return Optional.empty();
        }
        return Optional.of(current.toBuilder().status(ReminderStatus.CANCELLED).snoozedUntil(null)
                .updatedAt(now).build());
    }

    /** True when an armed reminder's effective fire time lies in {@code [from, to]}. */
    public static boolean isDue(Reminder r, Instant from, Instant to) {
        if (!r.status().isArmed()) return false;
        Instant t = r.effectiveFireAt();
        return t != null && !t.isBefore(from) && !t.isAfter(to);
    }

    // --- helpers ---

    static Map<String, Object> withRecurrenceAnchor(Map<String, Object> metadata, Instant dtstart) {
        Map<String, Object> m = new LinkedHashMap<>(metadata == null ? Map.of() : metadata);
        m.put(Reminder.META_RRULE_DTSTART, dtstart.toString());
        m.put(Reminder.META_RRULE_OCCURRENCE, 1);
        return m;
    }

    static Instant dtstart(Reminder r) {
        Object v = r.metadata().get(Reminder.META_RRULE_DTSTART);
        if (v != null) {
            try {
                return Instant.parse(v.toString());
            } catch (DateTimeException ignored) {
                // fall through
            }
        }
        return r.fireAt();
    }

    static ZoneId zone(Reminder r) {
        Object v = r.metadata().get(Reminder.META_TIMEZONE);
        if (v != null) {
            try {
                return ZoneId.of(v.toString());
            } catch (DateTimeException ignored) {
                // fall through
            }
        }
        return ZoneOffset.UTC;
    }

    public static Instant toInstant(Object v, String field) {
        if (v == null) {
            throw new IllegalArgumentException(field + " must not be null");
        }
        if (v instanceof Instant i) return i;
        if (v instanceof Number n) return Instant.ofEpochSecond(n.longValue());
        try {
            return Instant.parse(v.toString());
        } catch (DateTimeException e) {
            throw new IllegalArgumentException(field + " must be an ISO-8601 instant (e.g. 2026-12-16T15:00:00Z), got '" + v + "'");
        }
    }

    public static int toInt(Object v, String field) {
        if (v instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(v.toString().trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(field + " must be an integer, got '" + v + "'");
        }
    }

    public static List<String> toStringList(Object v) {
        if (v == null) return List.of();
        if (v instanceof Collection<?> c) {
            List<String> out = new ArrayList<>();
            for (Object o : c) {
                if (o != null && !o.toString().isBlank()) out.add(o.toString().trim());
            }
            return out;
        }
        String s = v.toString();
        if (s.isBlank()) return List.of();
        List<String> out = new ArrayList<>();
        for (String part : s.split(",")) {
            if (!part.isBlank()) out.add(part.trim());
        }
        return out;
    }
}
