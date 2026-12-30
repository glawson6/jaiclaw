package io.jaiclaw.reminders.delivery;

/** Short-id helper: the first 8 characters of a reminder id, shown in messages as {@code [r:xxxxxxxx]}. */
public final class ReminderIds {

    public static final int SHORT_LENGTH = 8;

    private ReminderIds() {}

    public static String shortId(String id) {
        if (id == null) return "?";
        String compact = id.strip();
        return compact.length() <= SHORT_LENGTH ? compact : compact.substring(0, SHORT_LENGTH);
    }

    /** The tag appended to every message, e.g. {@code [r:1a2b3c4d]}. */
    public static String tag(String id) {
        return "[r:" + shortId(id) + "]";
    }
}
