package io.jaiclaw.calendar.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A first-class reminder. Stored by a {@link io.jaiclaw.calendar.provider.ReminderProvider};
 * delivered by a client that polls for due reminders. Mirrors the OpenAPI {@code Reminder}
 * schema (plus {@code tenantId} and {@code metadata}).
 *
 * <p>A reminder is either standalone (absolute {@code fireAt}) or linked to an event
 * ({@code eventId}). A linked reminder with {@code offsetMinutes} fires that many minutes
 * before the event start; {@code fireAt} is derived and follows the event when it moves.
 *
 * @param id             reminder id
 * @param tenantId       owning tenant
 * @param calendarId     calendar of the linked event (nullable)
 * @param eventId        linked event (nullable)
 * @param title          short notification text
 * @param message        optional longer body
 * @param fireAt         when the reminder fires
 * @param offsetMinutes  minutes before the linked event's start (nullable)
 * @param channels       delivery channels; empty means the delivery client's defaults
 * @param status         lifecycle state
 * @param snoozedUntil   when a SNOOZED reminder fires again
 * @param sentAt         last delivery time
 * @param ackedAt        when the user acknowledged it
 * @param recurrenceRule iCalendar RRULE for repeating reminders (nullable)
 * @param metadata       free-form data (recurrence bookkeeping lives under {@code rrule.*} keys)
 * @param createdAt      creation time
 * @param updatedAt      last modification time
 */
public record Reminder(
        String id,
        String tenantId,
        String calendarId,
        String eventId,
        String title,
        String message,
        Instant fireAt,
        Integer offsetMinutes,
        List<String> channels,
        ReminderStatus status,
        Instant snoozedUntil,
        Instant sentAt,
        Instant ackedAt,
        String recurrenceRule,
        Map<String, Object> metadata,
        Instant createdAt,
        Instant updatedAt
) {
    /** Metadata key: first occurrence of a recurring reminder (ISO-8601 instant). */
    public static final String META_RRULE_DTSTART = "rrule.dtstart";
    /** Metadata key: 1-based index of the occurrence {@code fireAt} currently points at. */
    public static final String META_RRULE_OCCURRENCE = "rrule.occurrence";
    /** Metadata key: zone id used to expand the RRULE (defaults to UTC). */
    public static final String META_TIMEZONE = "timezone";
    /** Metadata key: channels the delivery client reported on the last markSent. */
    public static final String META_SENT_CHANNELS = "sentChannels";

    @JsonCreator
    public Reminder {
        channels = channels == null ? List.of() : List.copyOf(channels);
        metadata = metadata == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
        if (status == null) {
            status = ReminderStatus.PENDING;
        }
    }

    /** When the reminder will actually fire: {@code snoozedUntil} while snoozed, else {@code fireAt}. */
    @JsonIgnore
    public Instant effectiveFireAt() {
        return status == ReminderStatus.SNOOZED && snoozedUntil != null ? snoozedUntil : fireAt;
    }

    /** True when linked to an event. */
    @JsonIgnore
    public boolean isEventLinked() {
        return eventId != null && !eventId.isBlank();
    }

    /** True when the reminder has an RRULE. */
    @JsonIgnore
    public boolean isRecurring() {
        return recurrenceRule != null && !recurrenceRule.isBlank();
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder toBuilder() {
        return new Builder()
                .id(id).tenantId(tenantId).calendarId(calendarId).eventId(eventId).title(title)
                .message(message).fireAt(fireAt).offsetMinutes(offsetMinutes).channels(channels)
                .status(status).snoozedUntil(snoozedUntil).sentAt(sentAt).ackedAt(ackedAt)
                .recurrenceRule(recurrenceRule).metadata(metadata)
                .createdAt(createdAt).updatedAt(updatedAt);
    }

    public static class Builder {
        private String id;
        private String tenantId;
        private String calendarId;
        private String eventId;
        private String title;
        private String message;
        private Instant fireAt;
        private Integer offsetMinutes;
        private List<String> channels = List.of();
        private ReminderStatus status = ReminderStatus.PENDING;
        private Instant snoozedUntil;
        private Instant sentAt;
        private Instant ackedAt;
        private String recurrenceRule;
        private Map<String, Object> metadata = Map.of();
        private Instant createdAt;
        private Instant updatedAt;

        public Builder id(String id) { this.id = id; return this; }
        public Builder tenantId(String tenantId) { this.tenantId = tenantId; return this; }
        public Builder calendarId(String calendarId) { this.calendarId = calendarId; return this; }
        public Builder eventId(String eventId) { this.eventId = eventId; return this; }
        public Builder title(String title) { this.title = title; return this; }
        public Builder message(String message) { this.message = message; return this; }
        public Builder fireAt(Instant fireAt) { this.fireAt = fireAt; return this; }
        public Builder offsetMinutes(Integer offsetMinutes) { this.offsetMinutes = offsetMinutes; return this; }
        public Builder channels(List<String> channels) { this.channels = channels; return this; }
        public Builder status(ReminderStatus status) { this.status = status; return this; }
        public Builder snoozedUntil(Instant snoozedUntil) { this.snoozedUntil = snoozedUntil; return this; }
        public Builder sentAt(Instant sentAt) { this.sentAt = sentAt; return this; }
        public Builder ackedAt(Instant ackedAt) { this.ackedAt = ackedAt; return this; }
        public Builder recurrenceRule(String recurrenceRule) { this.recurrenceRule = recurrenceRule; return this; }
        public Builder metadata(Map<String, Object> metadata) { this.metadata = metadata; return this; }
        public Builder createdAt(Instant createdAt) { this.createdAt = createdAt; return this; }
        public Builder updatedAt(Instant updatedAt) { this.updatedAt = updatedAt; return this; }

        public Reminder build() {
            return new Reminder(id, tenantId, calendarId, eventId, title, message, fireAt,
                    offsetMinutes, channels, status, snoozedUntil, sentAt, ackedAt,
                    recurrenceRule, metadata, createdAt, updatedAt);
        }
    }
}
