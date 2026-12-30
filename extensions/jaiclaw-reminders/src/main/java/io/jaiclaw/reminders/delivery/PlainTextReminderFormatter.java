package io.jaiclaw.reminders.delivery;

import io.jaiclaw.calendar.model.CalendarEvent;
import io.jaiclaw.calendar.model.Reminder;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Default {@link ReminderFormatter}: plain text that reads well on Telegram, e-mail, SMS and as a
 * macOS notification. Layout:
 * <pre>
 * Task due: Call Bob                       ← headline
 * Due 15:00 today (in 15 min)
 * Ask about the contract                   ← reminder message, when set
 * [r:1a2b3c4d] Reply "done" when finished, or "snooze 30m".
 * </pre>
 * An escalation starts with {@code Still pending (not acknowledged):}.
 */
public class PlainTextReminderFormatter implements ReminderFormatter {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);
    private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("EEE MMM d HH:mm", Locale.ENGLISH);

    @Override
    public String format(ReminderNotice notice, String channelId) {
        Reminder r = notice.reminder();
        StringBuilder sb = new StringBuilder();
        if (notice.escalation()) {
            sb.append("Still pending (not acknowledged): ");
        }
        sb.append(headline(notice)).append('\n');

        String when = whenLine(notice);
        if (when != null) sb.append(when).append('\n');

        CalendarEvent event = notice.event();
        if (notice.kind() == NoticeKind.EVENT && event != null && event.location() != null
                && !event.location().isBlank()) {
            sb.append("Where: ").append(event.location().strip()).append('\n');
        }
        if (r.message() != null && !r.message().isBlank()) {
            sb.append(r.message().strip()).append('\n');
        }
        sb.append(ReminderIds.tag(r.id())).append(' ').append(hint(notice.kind()));
        return sb.toString();
    }

    protected String headline(ReminderNotice notice) {
        String title = title(notice);
        return switch (notice.kind()) {
            case EVENT -> "Reminder: " + title;
            case TASK_DUE -> "Task due: " + title;
            case TASK_OVERDUE -> "Overdue task: " + title;
            case REMINDER -> "Reminder: " + title;
        };
    }

    protected String whenLine(ReminderNotice notice) {
        Instant at = notice.dueAt();
        if (at == null) return null;
        String time = formatTime(at, notice.now(), notice.zone());
        String rel = relative(at, notice.now());
        return switch (notice.kind()) {
            case EVENT -> "Starts " + time + " (" + rel + ")";
            case TASK_DUE -> "Due " + time + " (" + rel + ")";
            case TASK_OVERDUE -> "Was due " + time + " (" + rel + ")";
            case REMINDER -> null;
        };
    }

    protected String hint(NoticeKind kind) {
        return switch (kind) {
            case EVENT -> "Reply \"snooze 10m\" to be reminded again, or \"ok\" to dismiss.";
            case TASK_DUE -> "Reply \"done\" when finished, or \"snooze 30m\".";
            case TASK_OVERDUE -> "Reply \"done\", \"snooze 30m\" or \"move to <day/time>\".";
            case REMINDER -> "Reply \"done\" or \"snooze 30m\".";
        };
    }

    private static String title(ReminderNotice notice) {
        Reminder r = notice.reminder();
        if (r.title() != null && !r.title().isBlank()) return r.title().strip();
        CalendarEvent e = notice.event();
        if (e != null && e.title() != null && !e.title().isBlank()) return e.title().strip();
        return "(untitled)";
    }

    static String formatTime(Instant at, Instant now, ZoneId zone) {
        ZonedDateTime t = at.atZone(zone);
        LocalDate today = now.atZone(zone).toLocalDate();
        LocalDate day = t.toLocalDate();
        if (day.equals(today)) return TIME.format(t) + " today";
        if (day.equals(today.plusDays(1))) return TIME.format(t) + " tomorrow";
        if (day.equals(today.minusDays(1))) return TIME.format(t) + " yesterday";
        return DAY_TIME.format(t);
    }

    static String relative(Instant at, Instant now) {
        Duration d = Duration.between(now, at);
        boolean future = !d.isNegative();
        long minutes = Math.abs(d.toMinutes());
        if (minutes < 1) return "now";
        String amount;
        if (minutes < 60) {
            amount = minutes + " min";
        } else if (minutes < 48 * 60) {
            long h = minutes / 60;
            long m = minutes % 60;
            amount = h + " h" + (m == 0 ? "" : " " + m + " min");
        } else {
            amount = (minutes / (24 * 60)) + " days";
        }
        return future ? "in " + amount : amount + " ago";
    }
}
