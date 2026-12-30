package io.jaiclaw.calendar.provider;

/**
 * A calendar resource (event, task or reminder) does not exist for the tenant.
 *
 * <p>Follows the pre-existing convention: a {@link RuntimeException} whose message is
 * {@code "<Kind> not found: <id>"} (e.g. {@code "Event not found: evt-1"}). REST layers
 * map it to 404; MCP tools return the message as an {@code isError} result.
 * Lookups ({@code getEvent}, {@code getReminder}) on providers still return an empty
 * {@code Mono}; this exception is raised by mutations and by the service layer.
 */
public class CalendarNotFoundException extends RuntimeException {

    private final String resourceType;
    private final String resourceId;

    public CalendarNotFoundException(String resourceType, String resourceId) {
        super(resourceType + " not found: " + resourceId);
        this.resourceType = resourceType;
        this.resourceId = resourceId;
    }

    public static CalendarNotFoundException event(String eventId) {
        return new CalendarNotFoundException("Event", eventId);
    }

    public static CalendarNotFoundException reminder(String reminderId) {
        return new CalendarNotFoundException("Reminder", reminderId);
    }

    public String resourceType() {
        return resourceType;
    }

    public String resourceId() {
        return resourceId;
    }
}
