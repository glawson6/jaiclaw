package io.jaiclaw.calendar.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * What a {@link CalendarEvent} represents.
 *
 * <p>{@link #EVENT} is a normal calendar entry. {@link #TASK} is a to-do whose
 * {@code startTime} is its due time; it stays open until it is completed
 * ({@link CalendarEvent#completedAt()} set).
 *
 * <p>The JSON form is lower-case ({@code "event"} / {@code "task"}) to match the
 * calendar OpenAPI {@code EventKind} schema. Parsing is case-insensitive and a
 * null/blank value means {@link #EVENT}.
 */
public enum EventKind {
    EVENT("event"),
    TASK("task");

    private final String value;

    EventKind(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    @JsonCreator
    public static EventKind fromValue(String value) {
        if (value == null || value.isBlank()) {
            return EVENT;
        }
        for (EventKind kind : values()) {
            if (kind.value.equalsIgnoreCase(value.trim()) || kind.name().equalsIgnoreCase(value.trim())) {
                return kind;
            }
        }
        throw new IllegalArgumentException("Unknown event kind: " + value + " (expected event or task)");
    }

    @Override
    public String toString() {
        return value;
    }
}
