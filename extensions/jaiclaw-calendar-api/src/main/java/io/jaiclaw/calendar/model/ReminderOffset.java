package io.jaiclaw.calendar.model;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.List;

/**
 * Shorthand used when creating an event: fire a reminder {@code minutes} before the
 * event start, delivered on channel {@code type}. Mirrors the OpenAPI
 * {@code ReminderOffset} schema. Each offset becomes a first-class {@link Reminder}.
 *
 * @param type    delivery channel ({@code email}, {@code notification}, {@code sms},
 *                {@code telegram}, {@code macos}); {@code notification} (or null) means
 *                "the delivery client's default channels"
 * @param minutes minutes before the event start (0..43200)
 */
public record ReminderOffset(String type, int minutes) {

    public static final String DEFAULT_CHANNEL_TYPE = "notification";

    public ReminderOffset {
        if (minutes < 0 || minutes > 43200) {
            throw new IllegalArgumentException("Reminder minutes must be between 0 and 43200, got " + minutes);
        }
    }

    /** Channels for the resulting reminder: empty for {@code notification}/null (client defaults). */
    @JsonIgnore
    public List<String> channels() {
        if (type == null || type.isBlank() || DEFAULT_CHANNEL_TYPE.equalsIgnoreCase(type.trim())) {
            return List.of();
        }
        return List.of(type.trim().toLowerCase());
    }
}
