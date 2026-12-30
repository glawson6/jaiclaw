package io.jaiclaw.calendar.tool;

import tools.jackson.databind.ObjectMapper;
import io.jaiclaw.calendar.config.CalendarProperties;
import io.jaiclaw.calendar.mcp.CalendarToolArgs;
import io.jaiclaw.calendar.service.CalendarService;
import io.jaiclaw.calendar.util.CalendarEventValidator;
import io.jaiclaw.core.tool.ToolContext;
import io.jaiclaw.core.tool.ToolDefinition;
import io.jaiclaw.core.tool.ToolResult;
import io.jaiclaw.tools.ToolCatalog;

import java.util.Map;

/**
 * Unified calendar event creation tool supporting explicit times or auto-scheduling, events
 * or tasks ({@code kind}), and reminders. Shares its flow with the MCP {@code create_event}
 * tool via {@link CalendarToolArgs#createEvent}.
 */
public class CreateEventTool extends AbstractCalendarTool {

    private static final String INPUT_SCHEMA = """
            {"type":"object","properties":{
            "title":{"type":"string","description":"Event title"},
            "kind":{"type":"string","enum":["event","task"],"description":"event (default) or task (startTime is the due time)"},
            "email":{"type":"string","description":"Organizer email"},
            "organizer":{"type":"string","description":"Event organizer name"},
            "description":{"type":"string","description":"Event description"},
            "location":{"type":"string","description":"Event location"},
            "tenantId":{"type":"string","description":"Tenant ID (optional)"},
            "calendarId":{"type":"string","description":"Calendar ID (optional)"},
            "startTime":{"type":"string","description":"Start time ISO 8601 (explicit mode; due time for a task)"},
            "endTime":{"type":"string","description":"End time ISO 8601 (explicit mode; optional for tasks/all-day)"},
            "durationMinutes":{"type":"integer","description":"Duration in minutes (auto-schedule mode when no startTime)"},
            "earliestTime":{"type":"string","description":"Earliest time for auto-scheduling"},
            "latestTime":{"type":"string","description":"Latest time for auto-scheduling"},
            "allDay":{"type":"boolean","description":"All-day event"},
            "attendees":{"type":"array","items":{"type":"string"},"description":"Attendee email addresses"},
            "recurrenceRule":{"type":"string","description":"iCalendar RRULE"},
            "reminders":{"type":"array","description":"Reminders before the start","items":{"type":"object","properties":{
            "type":{"type":"string","enum":["email","notification","sms","telegram","macos"]},
            "minutes":{"type":"integer","minimum":0,"maximum":43200}},"required":["type","minutes"]}}
            },"required":["title"]}""";

    private final CalendarEventValidator validator;

    public CreateEventTool(CalendarService calendarService, CalendarProperties properties,
                           ObjectMapper objectMapper, CalendarEventValidator validator) {
        super(new ToolDefinition("calendar_create_event",
                "Create a calendar event or task with explicit times or auto-scheduling, optionally with reminders",
                ToolCatalog.SECTION_CALENDAR, INPUT_SCHEMA), calendarService, properties, objectMapper);
        this.validator = validator;
    }

    @Override
    protected ToolResult doExecute(Map<String, Object> params, ToolContext context) throws Exception {
        requireParam(params, "title");
        try {
            return jsonSuccess(CalendarToolArgs.createEvent(calendarService, validator, properties,
                    resolveTenantId(params), params));
        } catch (IllegalArgumentException e) {
            return jsonSuccess(Map.of("success", false, "error", e.getMessage()));
        }
    }
}
