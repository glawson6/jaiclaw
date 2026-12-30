package io.jaiclaw.calendar.mcp;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import io.jaiclaw.calendar.config.CalendarProperties;
import io.jaiclaw.calendar.model.CalendarEvent;
import io.jaiclaw.calendar.model.CalendarInfo;
import io.jaiclaw.calendar.model.Reminder;
import io.jaiclaw.calendar.model.ReminderStatus;
import io.jaiclaw.calendar.model.TimeSlot;
import io.jaiclaw.calendar.provider.CalendarNotFoundException;
import io.jaiclaw.calendar.provider.ReminderConflictException;
import io.jaiclaw.calendar.service.CalendarService;
import io.jaiclaw.calendar.service.ReminderService;
import io.jaiclaw.calendar.util.CalendarEventValidator;
import io.jaiclaw.calendar.util.DateParsingUtil;
import io.jaiclaw.core.mcp.McpToolDefinition;
import io.jaiclaw.core.mcp.McpToolProvider;
import io.jaiclaw.core.mcp.McpToolResult;
import io.jaiclaw.core.tenant.CrossTenantAccessException;
import io.jaiclaw.core.tenant.TenantArgResolver;
import io.jaiclaw.core.tenant.TenantContext;
import io.jaiclaw.core.tenant.TenantContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static io.jaiclaw.calendar.mcp.CalendarToolArgs.await;
import static io.jaiclaw.calendar.mcp.CalendarToolArgs.optInstant;
import static io.jaiclaw.calendar.mcp.CalendarToolArgs.optInt;
import static io.jaiclaw.calendar.mcp.CalendarToolArgs.optString;
import static io.jaiclaw.calendar.mcp.CalendarToolArgs.optStringList;
import static io.jaiclaw.calendar.mcp.CalendarToolArgs.requireString;
import static io.jaiclaw.calendar.mcp.CalendarToolArgs.stringOrDefault;

/**
 * MCP tool provider exposing calendar, task and reminder tools (server name {@code calendar}).
 *
 * <p>Tool names, descriptions and input schemas follow the calendar OpenAPI contract
 * ({@code taptech-ai-agent-mcp-calendar-server/src/main/resources/api/openapi.yaml}): each
 * operation with an {@code x-mcp} name becomes a tool; operations marked
 * {@code x-mcp: {expose: false}} ({@code markReminderSent}, {@code listEventReminders}) are
 * deliberately absent — they exist only on {@link ReminderService}. The {@code X-Tenant-Id}
 * header maps to the optional {@code tenantId} argument and path parameters become arguments
 * ({@code calendarId} defaults to the configured default calendar). {@code get_available_slots}
 * and {@code time_lookup} predate the contract and are kept.
 *
 * <p>Errors come back as {@code isError} results carrying the same message the REST error
 * carries (not-found, conflict and validation messages are passed through verbatim).
 */
public class CalendarMcpToolProvider implements McpToolProvider {

    private static final Logger log = LoggerFactory.getLogger(CalendarMcpToolProvider.class);
    private static final String SERVER_NAME = "calendar";
    private static final String SERVER_DESCRIPTION = "Calendar management — events, tasks and reminders: create, list, "
            + "update, delete events, complete tasks, create/snooze/acknowledge reminders, find available slots";

    /** Reminder tools — present only when a {@link ReminderService} is available. */
    public static final List<String> REMINDER_TOOLS = List.of(
            "list_reminders", "create_reminder", "list_due_reminders", "get_reminder",
            "update_reminder", "delete_reminder", "ack_reminder", "snooze_reminder");

    private final CalendarService calendarService;
    private final ReminderService reminderService;
    private final CalendarProperties properties;
    private final CalendarEventValidator validator;
    private final ObjectMapper objectMapper;

    public CalendarMcpToolProvider(CalendarService calendarService, CalendarProperties properties,
                                   CalendarEventValidator validator, ObjectMapper objectMapper) {
        this(calendarService, calendarService != null ? calendarService.reminderService() : null,
                properties, validator, objectMapper);
    }

    public CalendarMcpToolProvider(CalendarService calendarService, ReminderService reminderService,
                                   CalendarProperties properties, CalendarEventValidator validator,
                                   ObjectMapper objectMapper) {
        this.calendarService = calendarService;
        this.reminderService = reminderService;
        this.properties = properties;
        this.validator = validator;
        this.objectMapper = objectMapper;
    }

    @Override
    public String getServerName() { return SERVER_NAME; }

    @Override
    public String getServerDescription() { return SERVER_DESCRIPTION; }

    @Override
    public List<McpToolDefinition> getTools() {
        List<McpToolDefinition> tools = new ArrayList<>(List.of(
                new McpToolDefinition("list_calendars", "Get calendars for a tenant. Retrieve all calendars for the tenant.", LIST_CALENDARS_SCHEMA),
                new McpToolDefinition("create_calendar", "Create a new calendar for the tenant.", CREATE_CALENDAR_SCHEMA),
                new McpToolDefinition("list_events", "Get calendar events within a date or datetime range.", LIST_EVENTS_SCHEMA),
                new McpToolDefinition("create_event", "Create calendar event. Create a new event or task (kind=task: a to-do "
                        + "whose startTime is its due time) with explicit times or auto-scheduling. `reminders` creates "
                        + "first-class reminders fired `minutes` before the start.", CREATE_EVENT_SCHEMA),
                new McpToolDefinition("get_event", "Get single event. Retrieve details of a specific event in a calendar, "
                        + "including its reminders.", GET_EVENT_SCHEMA),
                new McpToolDefinition("update_event", "Update event. Update an existing event in a calendar. Moving the "
                        + "start re-schedules its offset reminders.", UPDATE_EVENT_SCHEMA),
                new McpToolDefinition("delete_event", "Delete event. Delete an event from a calendar; its pending "
                        + "reminders are cancelled.", DELETE_EVENT_SCHEMA)));
        if (reminderService != null) {
            tools.addAll(List.of(
                    new McpToolDefinition("list_reminders", "List reminders. List reminders, optionally filtered by the "
                            + "event they belong to and by status. Use this to answer \"what reminders do I have\" or to "
                            + "find a reminder id before updating, snoozing or deleting it. Ordered by fireAt ascending.",
                            LIST_REMINDERS_SCHEMA),
                    new McpToolDefinition("create_reminder", "Create reminder. Either give an absolute `fireAt`, or link it "
                            + "to an event with `eventId` + `offsetMinutes` (fires that many minutes before the event start "
                            + "and follows the event if it moves). Standalone reminders need a `title`.",
                            CREATE_REMINDER_SCHEMA),
                    new McpToolDefinition("list_due_reminders", "List due reminders. Reminders that are PENDING or SNOOZED "
                            + "and whose effective fire time (snoozedUntil, else fireAt) falls in [asOf - lookbackMinutes, "
                            + "asOf]. Delivery clients poll this; an agent can use it to answer \"what is due right now\".",
                            LIST_DUE_REMINDERS_SCHEMA),
                    new McpToolDefinition("get_reminder", "Get reminder. Get one reminder by id.", REMINDER_ID_SCHEMA),
                    new McpToolDefinition("update_reminder", "Update reminder. Change a reminder's text, time, channels or "
                            + "recurrence. Changing fireAt or offsetMinutes on a SENT or ACKED reminder re-arms it (status "
                            + "back to PENDING). Set status CANCELLED to stop it without deleting it.",
                            UPDATE_REMINDER_SCHEMA),
                    new McpToolDefinition("delete_reminder", "Delete reminder. Permanently delete a reminder. Confirm with "
                            + "the user first.", REMINDER_ID_SCHEMA),
                    new McpToolDefinition("ack_reminder", "Acknowledge reminder. The user has seen the reminder (\"got it\", "
                            + "\"ok\"). Stops escalation and re-sends. Does not complete the underlying task — use "
                            + "complete_task for that.", REMINDER_ID_SCHEMA),
                    new McpToolDefinition("snooze_reminder", "Snooze reminder. Fire the reminder again later (\"snooze "
                            + "30m\", \"remind me again at 4pm\"). Give either `minutes` (from now) or an absolute `until`.",
                            SNOOZE_REMINDER_SCHEMA)));
        }
        tools.addAll(List.of(
                new McpToolDefinition("complete_task", "Complete task. Mark a task (event of kind `task`) done (\"done\", "
                        + "\"finished calling Bob\"). Cancels its pending reminders. Fails for a plain event.",
                        COMPLETE_TASK_SCHEMA),
                new McpToolDefinition("list_open_tasks", "List open tasks. Tasks not yet completed, ordered by due time. "
                        + "Pass `dueBefore` to get overdue tasks (dueBefore = now) or what is due by a deadline.",
                        LIST_OPEN_TASKS_SCHEMA),
                new McpToolDefinition("get_available_slots", "Find available time slots", GET_SLOTS_SCHEMA),
                new McpToolDefinition("time_lookup", "Get current date and time", TIME_LOOKUP_SCHEMA)));
        return List.copyOf(tools);
    }

    @Override
    public McpToolResult execute(String toolName, Map<String, Object> args, TenantContext tenant) {
        Map<String, Object> a = args != null ? args : Map.of();
        return TenantContextHolder.withTenant(tenant, () -> {
            try {
                if (reminderService == null && REMINDER_TOOLS.contains(toolName)) {
                    return McpToolResult.error("Unknown tool: " + toolName);
                }
                return switch (toolName) {
                    case "create_event" -> handleCreateEvent(a, tenant);
                    case "list_events" -> handleListEvents(a, tenant);
                    case "get_event" -> handleGetEvent(a, tenant);
                    case "update_event" -> handleUpdateEvent(a, tenant);
                    case "delete_event" -> handleDeleteEvent(a, tenant);
                    case "get_available_slots" -> handleGetAvailableSlots(a);
                    case "list_calendars" -> handleListCalendars(a, tenant);
                    case "create_calendar" -> handleCreateCalendar(a, tenant);
                    case "time_lookup" -> handleTimeLookup(a);
                    case "list_reminders" -> handleListReminders(a, tenant);
                    case "create_reminder" -> handleCreateReminder(a, tenant);
                    case "list_due_reminders" -> handleListDueReminders(a, tenant);
                    case "get_reminder" -> handleGetReminder(a, tenant);
                    case "update_reminder" -> handleUpdateReminder(a, tenant);
                    case "delete_reminder" -> handleDeleteReminder(a, tenant);
                    case "ack_reminder" -> handleAckReminder(a, tenant);
                    case "snooze_reminder" -> handleSnoozeReminder(a, tenant);
                    case "complete_task" -> handleCompleteTask(a, tenant);
                    case "list_open_tasks" -> handleListOpenTasks(a, tenant);
                    default -> McpToolResult.error("Unknown tool: " + toolName);
                };
            } catch (CrossTenantAccessException e) {
                log.warn("MCP tool '{}' rejected: {}", toolName, e.getMessage());
                return McpToolResult.error("cross-tenant access denied");
            } catch (CalendarNotFoundException | ReminderConflictException | IllegalArgumentException e) {
                // Same message the REST error body carries (404 / 409 / 400).
                log.debug("MCP tool '{}' failed: {}", toolName, e.getMessage());
                return McpToolResult.error(e.getMessage());
            } catch (Exception e) {
                log.error("MCP tool execution failed: {}", toolName, e);
                return McpToolResult.error("Tool execution failed: " + e.getMessage());
            }
        });
    }

    // --- events ---

    private McpToolResult handleCreateEvent(Map<String, Object> args, TenantContext tenant) throws Exception {
        String tenantId = tenantId(args, tenant);
        return ok(CalendarToolArgs.createEvent(calendarService, validator, properties, tenantId, args));
    }

    private McpToolResult handleListEvents(Map<String, Object> args, TenantContext tenant) throws Exception {
        String tenantId = tenantId(args, tenant);
        String calendarId = calendarId(args);
        Instant start = DateParsingUtil.parseStartDate(requireString(args, "startDate"));
        Instant end = DateParsingUtil.parseEndDate(requireString(args, "endDate"));
        Integer limitArg = optInt(args, "limit");
        Integer limit = limitArg != null ? limitArg : 5;
        List<CalendarEvent> events = await(calendarService.listEvents(tenantId, calendarId, start, end, limit).collectList());
        return ok(Map.of("success", true, "events", events, "count", events.size()));
    }

    private McpToolResult handleGetEvent(Map<String, Object> args, TenantContext tenant) throws Exception {
        String eventId = requireString(args, "eventId");
        String tenantId = tenantId(args, tenant);
        CalendarEvent event = await(calendarService.requireEvent(tenantId, calendarId(args), eventId));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("event", event);
        if (reminderService != null) {
            result.put("reminders", await(reminderService.listReminders(tenantId, eventId, null, ReminderService.MAX_LIMIT)
                    .collectList()));
        }
        return ok(result);
    }

    private McpToolResult handleUpdateEvent(Map<String, Object> args, TenantContext tenant) throws Exception {
        String eventId = requireString(args, "eventId");
        String tenantId = tenantId(args, tenant);
        String calendarId = calendarId(args);
        Map<String, Object> updates = new HashMap<>();
        for (String field : new String[]{"title", "description", "startTime", "endTime", "location", "status",
                "kind", "recurrenceRule"}) {
            Object v = args.get(field);
            if (v != null) updates.put(field, v.toString());
        }
        if (args.get("allDay") != null) updates.put("allDay", CalendarToolArgs.optBoolean(args, "allDay"));
        if (args.get("attendees") != null) updates.put("attendees", CalendarToolArgs.optAttendees(args, "attendees"));
        if (updates.isEmpty()) return McpToolResult.error("No update fields provided");
        if (updates.containsKey("kind")) {
            updates.put("kind", io.jaiclaw.calendar.model.EventKind.fromValue(updates.get("kind").toString()));
        }
        CalendarEvent updated = await(calendarService.updateEvent(tenantId, calendarId, eventId, updates));
        return ok(Map.of("success", true, "event", updated));
    }

    private McpToolResult handleDeleteEvent(Map<String, Object> args, TenantContext tenant) throws Exception {
        String eventId = requireString(args, "eventId");
        String tenantId = tenantId(args, tenant);
        String calendarId = calendarId(args);
        await(calendarService.deleteEvent(tenantId, calendarId, eventId));
        return ok(Map.of("success", true, "deleted", true, "eventId", eventId));
    }

    private McpToolResult handleGetAvailableSlots(Map<String, Object> args) throws Exception {
        Instant start = DateParsingUtil.parseStartDate(requireString(args, "startDate"));
        Instant end = DateParsingUtil.parseEndDate(requireString(args, "endDate"));
        Integer durationMinutes = optInt(args, "durationMinutes");
        if (durationMinutes == null) throw new IllegalArgumentException("Missing required parameter: durationMinutes");
        List<TimeSlot> slots = await(calendarService.getAvailableSlots(start, end, durationMinutes * 60L).collectList());
        return ok(Map.of("success", true, "slots", slots, "count", slots.size()));
    }

    private McpToolResult handleListCalendars(Map<String, Object> args, TenantContext tenant) throws Exception {
        String tenantId = tenantId(args, tenant);
        List<CalendarInfo> calendars = await(calendarService.listCalendars(tenantId).collectList());
        return ok(Map.of("success", true, "calendars", calendars, "count", calendars.size()));
    }

    private McpToolResult handleCreateCalendar(Map<String, Object> args, TenantContext tenant) throws Exception {
        String calendarId = requireString(args, "calendarId");
        String name = requireString(args, "name");
        String tenantId = tenantId(args, tenant);
        CalendarInfo calendar = CalendarInfo.builder()
                .id(calendarId).tenantId(tenantId).name(name)
                .description(stringOrDefault(args, "description", ""))
                .color(stringOrDefault(args, "color", "#667eea"))
                .timezone(stringOrDefault(args, "timezone", "UTC"))
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        CalendarInfo created = await(calendarService.createCalendar(calendar));
        return ok(Map.of("success", true, "calendar", created));
    }

    private McpToolResult handleTimeLookup(Map<String, Object> args) throws Exception {
        String tz = stringOrDefault(args, "timezone", "UTC");
        ZoneId zoneId;
        try { zoneId = ZoneId.of(tz); } catch (Exception e) { zoneId = ZoneId.of("UTC"); }
        ZonedDateTime now = ZonedDateTime.now(zoneId);
        return ok(Map.of(
                "currentTime", now.format(DateTimeFormatter.ISO_ZONED_DATE_TIME),
                "timezone", zoneId.getId(), "utcTime", Instant.now().toString()));
    }

    // --- reminders ---

    private McpToolResult handleListReminders(Map<String, Object> args, TenantContext tenant) throws Exception {
        String tenantId = tenantId(args, tenant);
        ReminderStatus status = ReminderStatus.parse(optString(args, "status"));
        List<Reminder> reminders = await(reminderService.listReminders(tenantId, optString(args, "eventId"), status,
                optInt(args, "limit")).collectList());
        return ok(Map.of("success", true, "reminders", reminders, "count", reminders.size()));
    }

    private McpToolResult handleCreateReminder(Map<String, Object> args, TenantContext tenant) throws Exception {
        String tenantId = tenantId(args, tenant);
        List<String> channels = optStringList(args, "channels");
        Reminder draft = Reminder.builder()
                .tenantId(tenantId)
                .title(optString(args, "title"))
                .message(optString(args, "message"))
                .eventId(optString(args, "eventId"))
                .calendarId(optString(args, "calendarId"))
                .fireAt(optInstant(args, "fireAt"))
                .offsetMinutes(optInt(args, "offsetMinutes"))
                .channels(channels != null ? channels : List.of())
                .recurrenceRule(optString(args, "recurrenceRule"))
                .build();
        Reminder created = await(reminderService.createReminder(draft));
        return ok(Map.of("success", true, "reminder", created));
    }

    private McpToolResult handleListDueReminders(Map<String, Object> args, TenantContext tenant) throws Exception {
        String tenantId = tenantId(args, tenant);
        List<Reminder> due = await(reminderService.listDueReminders(tenantId, optInstant(args, "asOf"),
                optInt(args, "lookbackMinutes"), optInt(args, "limit")).collectList());
        return ok(Map.of("success", true, "reminders", due, "count", due.size()));
    }

    private McpToolResult handleGetReminder(Map<String, Object> args, TenantContext tenant) throws Exception {
        String tenantId = tenantId(args, tenant);
        Reminder reminder = await(reminderService.getReminder(tenantId, requireString(args, "reminderId")));
        return ok(Map.of("success", true, "reminder", reminder));
    }

    private McpToolResult handleUpdateReminder(Map<String, Object> args, TenantContext tenant) throws Exception {
        String reminderId = requireString(args, "reminderId");
        String tenantId = tenantId(args, tenant);
        Map<String, Object> updates = new HashMap<>();
        for (String field : new String[]{"title", "message", "fireAt", "offsetMinutes", "recurrenceRule", "status"}) {
            if (args.containsKey(field) && args.get(field) != null) updates.put(field, args.get(field));
        }
        if (args.get("channels") != null) updates.put("channels", optStringList(args, "channels"));
        if (args.get("metadata") instanceof Map<?, ?> metadata) updates.put("metadata", metadata);
        if (updates.isEmpty()) return McpToolResult.error("No update fields provided");
        Reminder updated = await(reminderService.updateReminder(tenantId, reminderId, updates));
        return ok(Map.of("success", true, "reminder", updated));
    }

    private McpToolResult handleDeleteReminder(Map<String, Object> args, TenantContext tenant) throws Exception {
        String reminderId = requireString(args, "reminderId");
        String tenantId = tenantId(args, tenant);
        await(reminderService.deleteReminder(tenantId, reminderId));
        return ok(Map.of("success", true, "deleted", true, "reminderId", reminderId));
    }

    private McpToolResult handleAckReminder(Map<String, Object> args, TenantContext tenant) throws Exception {
        String reminderId = requireString(args, "reminderId");
        Reminder acked = await(reminderService.acknowledge(tenantId(args, tenant), reminderId));
        return ok(Map.of("success", true, "reminder", acked));
    }

    private McpToolResult handleSnoozeReminder(Map<String, Object> args, TenantContext tenant) throws Exception {
        String reminderId = requireString(args, "reminderId");
        Reminder snoozed = await(reminderService.snooze(tenantId(args, tenant), reminderId,
                optInt(args, "minutes"), optInstant(args, "until")));
        return ok(Map.of("success", true, "reminder", snoozed));
    }

    // --- tasks ---

    private McpToolResult handleCompleteTask(Map<String, Object> args, TenantContext tenant) throws Exception {
        String eventId = requireString(args, "eventId");
        String tenantId = tenantId(args, tenant);
        CalendarEvent task = await(calendarService.completeTask(tenantId, calendarId(args), eventId, Instant.now()));
        return ok(Map.of("success", true, "task", task));
    }

    private McpToolResult handleListOpenTasks(Map<String, Object> args, TenantContext tenant) throws Exception {
        String tenantId = tenantId(args, tenant);
        List<CalendarEvent> tasks = await(calendarService.listOpenTasks(tenantId, optInstant(args, "dueBefore"),
                optInt(args, "limit")).collectList());
        return ok(Map.of("success", true, "tasks", tasks, "count", tasks.size()));
    }

    // --- helpers ---

    private String tenantId(Map<String, Object> args, TenantContext tenant) {
        return TenantArgResolver.resolveOrValidate(tenant, args, "tenantId", properties.defaultTenantId());
    }

    private String calendarId(Map<String, Object> args) {
        return stringOrDefault(args, "calendarId", properties.defaultCalendarName());
    }

    private McpToolResult ok(Object value) throws JacksonException {
        return McpToolResult.success(objectMapper.writeValueAsString(value));
    }

    // --- JSON Schema constants (mirroring the OpenAPI operations) ---

    private static final String TENANT_PROP = "\"tenantId\":{\"type\":\"string\",\"description\":\"Tenant identifier (X-Tenant-Id); defaults to the caller's tenant\"}";
    private static final String CALENDAR_PROP = "\"calendarId\":{\"type\":\"string\",\"description\":\"Calendar ID (defaults to the default calendar)\"}";
    private static final String LIMIT_PROP = "\"limit\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":500,\"default\":50,\"description\":\"Maximum number of results\"}";
    private static final String STATUS_ENUM = "[\"PENDING\",\"SENT\",\"ACKED\",\"SNOOZED\",\"CANCELLED\"]";

    private static final String CREATE_EVENT_SCHEMA = """
            {"type":"object","properties":{"title":{"type":"string","minLength":1,"maxLength":200,"description":"Event title"},\
            "kind":{"type":"string","enum":["event","task"],"default":"event","description":"event = normal calendar entry; task = to-do whose startTime is its due time"},\
            "email":{"type":"string","description":"Organizer email"},"organizer":{"type":"string","description":"Organizer name"},\
            "description":{"type":"string","maxLength":2000},"location":{"type":"string","maxLength":500},\
            %s,%s,\
            "startTime":{"type":"string","format":"date-time","description":"Start (due time for a task), ISO-8601"},\
            "endTime":{"type":"string","format":"date-time","description":"End, ISO-8601 (optional for tasks and all-day events)"},\
            "durationMinutes":{"type":"integer","minimum":1,"description":"Duration; without startTime the first free slot is chosen"},\
            "earliestTime":{"type":"string","description":"Earliest time for auto-scheduling"},"latestTime":{"type":"string","description":"Latest time for auto-scheduling"},\
            "allDay":{"type":"boolean","description":"Whether this is an all-day event"},\
            "attendees":{"type":"array","items":{"type":"string","format":"email"},"description":"Attendee email addresses"},\
            "recurrenceRule":{"type":"string","description":"iCalendar RRULE, e.g. FREQ=WEEKLY;BYDAY=MO"},\
            "reminders":{"type":"array","description":"Reminders fired `minutes` before the start; each becomes a first-class reminder",\
            "items":{"type":"object","properties":{"type":{"type":"string","enum":["email","notification","sms","telegram","macos"],\
            "description":"Delivery channel (notification = client default channels)"},"minutes":{"type":"integer","minimum":0,"maximum":43200}},\
            "required":["type","minutes"]}}},"required":["title"]}""".formatted(TENANT_PROP, CALENDAR_PROP);

    private static final String LIST_EVENTS_SCHEMA = """
            {"type":"object","properties":{"startDate":{"type":"string","description":"Start date or datetime (ISO-8601)"},\
            "endDate":{"type":"string","description":"End date or datetime (ISO-8601)"},\
            %s,%s,"limit":{"type":"integer"}},"required":["startDate","endDate"]}""".formatted(TENANT_PROP, CALENDAR_PROP);

    private static final String GET_EVENT_SCHEMA = """
            {"type":"object","properties":{"eventId":{"type":"string","description":"Event ID"},%s,%s},\
            "required":["eventId"]}""".formatted(CALENDAR_PROP, TENANT_PROP);

    private static final String UPDATE_EVENT_SCHEMA = """
            {"type":"object","properties":{"eventId":{"type":"string","description":"Event ID"},%s,%s,\
            "title":{"type":"string","minLength":1,"maxLength":200},"description":{"type":"string","maxLength":2000},\
            "startTime":{"type":"string","format":"date-time"},"endTime":{"type":"string","format":"date-time"},\
            "location":{"type":"string","maxLength":500},"status":{"type":"string","enum":["CONFIRMED","TENTATIVE","CANCELLED"]},\
            "kind":{"type":"string","enum":["event","task"]},"allDay":{"type":"boolean"},\
            "attendees":{"type":"array","items":{"type":"string","format":"email"}},\
            "recurrenceRule":{"type":"string"}},"required":["eventId"]}""".formatted(TENANT_PROP, CALENDAR_PROP);

    private static final String DELETE_EVENT_SCHEMA = """
            {"type":"object","properties":{"eventId":{"type":"string","description":"Event ID"},%s,%s},\
            "required":["eventId"]}""".formatted(TENANT_PROP, CALENDAR_PROP);

    private static final String GET_SLOTS_SCHEMA = """
            {"type":"object","properties":{"startDate":{"type":"string"},"endDate":{"type":"string"},\
            "durationMinutes":{"type":"integer"}},"required":["startDate","endDate","durationMinutes"]}""";

    private static final String LIST_CALENDARS_SCHEMA = """
            {"type":"object","properties":{%s}}""".formatted(TENANT_PROP);

    private static final String CREATE_CALENDAR_SCHEMA = """
            {"type":"object","properties":{"calendarId":{"type":"string","minLength":1,"maxLength":100,"pattern":"^[a-z0-9-]+$",\
            "description":"Unique calendar identifier (lowercase letters, numbers, and hyphens only)"},\
            "name":{"type":"string","minLength":1,"maxLength":200},%s,"description":{"type":"string","maxLength":1000},\
            "color":{"type":"string","pattern":"^#[0-9A-Fa-f]{6}$"},"timezone":{"type":"string"}},\
            "required":["calendarId","name"]}""".formatted(TENANT_PROP);

    private static final String TIME_LOOKUP_SCHEMA = """
            {"type":"object","properties":{"timezone":{"type":"string"}}}""";

    private static final String LIST_REMINDERS_SCHEMA = """
            {"type":"object","properties":{%s,"eventId":{"type":"string","description":"Only reminders linked to this event"},\
            "status":{"type":"string","enum":%s,"description":"Only reminders in this status"},%s}}"""
            .formatted(TENANT_PROP, STATUS_ENUM, LIMIT_PROP);

    private static final String CREATE_REMINDER_SCHEMA = """
            {"type":"object","description":"Give `fireAt`, or `eventId` + `offsetMinutes`. Standalone reminders need `title`.",\
            "properties":{%s,"title":{"type":"string","minLength":1,"maxLength":200},"message":{"type":"string","maxLength":2000},\
            "eventId":{"type":"string"},"calendarId":{"type":"string","description":"Calendar of the linked event (defaults to the default calendar)"},\
            "fireAt":{"type":"string","format":"date-time"},"offsetMinutes":{"type":"integer","minimum":0,"maximum":43200},\
            "channels":{"type":"array","items":{"type":"string"},"description":"Delivery channels; empty means the client's defaults"},\
            "recurrenceRule":{"type":"string","description":"iCalendar RRULE (FREQ=DAILY|WEEKLY|MONTHLY|YEARLY, INTERVAL, BYDAY, COUNT, UNTIL)"}}}"""
            .formatted(TENANT_PROP);

    private static final String LIST_DUE_REMINDERS_SCHEMA = """
            {"type":"object","properties":{%s,"asOf":{"type":"string","format":"date-time","description":"Upper bound (ISO-8601 instant). Defaults to now."},\
            "lookbackMinutes":{"type":"integer","minimum":1,"maximum":10080,"default":60,"description":"How far before asOf to look for missed reminders"},\
            %s}}""".formatted(TENANT_PROP, LIMIT_PROP);

    private static final String REMINDER_ID_SCHEMA = """
            {"type":"object","properties":{"reminderId":{"type":"string","description":"Reminder ID"},%s},\
            "required":["reminderId"]}""".formatted(TENANT_PROP);

    private static final String UPDATE_REMINDER_SCHEMA = """
            {"type":"object","properties":{"reminderId":{"type":"string","description":"Reminder ID"},%s,\
            "title":{"type":"string","minLength":1,"maxLength":200},"message":{"type":"string","maxLength":2000},\
            "fireAt":{"type":"string","format":"date-time"},"offsetMinutes":{"type":"integer","minimum":0,"maximum":43200},\
            "channels":{"type":"array","items":{"type":"string"}},"recurrenceRule":{"type":"string"},\
            "status":{"type":"string","enum":["PENDING","CANCELLED"],"description":"Re-arm (PENDING) or cancel (CANCELLED)"},\
            "metadata":{"type":"object","additionalProperties":true,"description":"Merged into existing metadata; a key set to null is removed. rrule.* keys are server-managed."}},\
            "required":["reminderId"]}""".formatted(TENANT_PROP);

    private static final String SNOOZE_REMINDER_SCHEMA = """
            {"type":"object","description":"Exactly one of `minutes` or `until`.","properties":{\
            "reminderId":{"type":"string","description":"Reminder ID"},%s,\
            "minutes":{"type":"integer","minimum":1,"maximum":10080},"until":{"type":"string","format":"date-time"}},\
            "required":["reminderId"]}""".formatted(TENANT_PROP);

    private static final String COMPLETE_TASK_SCHEMA = """
            {"type":"object","properties":{"eventId":{"type":"string","description":"Event ID of the task"},%s,%s},\
            "required":["eventId"]}""".formatted(CALENDAR_PROP, TENANT_PROP);

    private static final String LIST_OPEN_TASKS_SCHEMA = """
            {"type":"object","properties":{%s,"dueBefore":{"type":"string","format":"date-time","description":"Only tasks due before this instant"},\
            %s}}""".formatted(TENANT_PROP, LIMIT_PROP);
}
