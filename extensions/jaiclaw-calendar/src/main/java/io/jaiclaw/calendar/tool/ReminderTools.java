package io.jaiclaw.calendar.tool;

import io.jaiclaw.calendar.mcp.CalendarMcpToolProvider;
import io.jaiclaw.core.mcp.McpToolDefinition;
import io.jaiclaw.core.tool.ToolCallback;
import io.jaiclaw.tools.ToolRegistry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Registry tools for reminders and tasks, mirroring the MCP tool set of
 * {@link CalendarMcpToolProvider} (they delegate to it — see {@link McpDelegatingCalendarTool}).
 *
 * <ul>
 *   <li>Reminders ({@code reminder_*}): {@code reminder_create}, {@code reminder_list},
 *       {@code reminder_list_due}, {@code reminder_get}, {@code reminder_update},
 *       {@code reminder_delete}, {@code reminder_ack}, {@code reminder_snooze}.</li>
 *   <li>Tasks/events ({@code calendar_*}): {@code calendar_get_event},
 *       {@code calendar_complete_task}, {@code calendar_list_open_tasks}.</li>
 * </ul>
 * There is deliberately no registry tool for {@code markReminderSent} (delivery-client only).
 */
public final class ReminderTools {

    /** registry name → MCP tool name. */
    public static final Map<String, String> REMINDER_TOOL_NAMES;
    public static final Map<String, String> TASK_TOOL_NAMES;

    static {
        Map<String, String> r = new LinkedHashMap<>();
        r.put("reminder_create", "create_reminder");
        r.put("reminder_list", "list_reminders");
        r.put("reminder_list_due", "list_due_reminders");
        r.put("reminder_get", "get_reminder");
        r.put("reminder_update", "update_reminder");
        r.put("reminder_delete", "delete_reminder");
        r.put("reminder_ack", "ack_reminder");
        r.put("reminder_snooze", "snooze_reminder");
        REMINDER_TOOL_NAMES = java.util.Collections.unmodifiableMap(r);

        Map<String, String> t = new LinkedHashMap<>();
        t.put("calendar_get_event", "get_event");
        t.put("calendar_complete_task", "complete_task");
        t.put("calendar_list_open_tasks", "list_open_tasks");
        TASK_TOOL_NAMES = java.util.Collections.unmodifiableMap(t);
    }

    private ReminderTools() {}

    /** All reminder and task registry tools available from the provider. */
    public static List<ToolCallback> all(CalendarMcpToolProvider mcpProvider) {
        Map<String, McpToolDefinition> byName = new LinkedHashMap<>();
        for (McpToolDefinition def : mcpProvider.getTools()) {
            byName.put(def.name(), def);
        }
        List<ToolCallback> tools = new ArrayList<>();
        Map<String, String> names = new LinkedHashMap<>(REMINDER_TOOL_NAMES);
        names.putAll(TASK_TOOL_NAMES);
        names.forEach((registryName, mcpName) -> {
            McpToolDefinition def = byName.get(mcpName);
            if (def != null) {
                tools.add(new McpDelegatingCalendarTool(registryName, def, mcpProvider));
            }
        });
        return tools;
    }

    public static void registerAll(ToolRegistry registry, CalendarMcpToolProvider mcpProvider) {
        registry.registerAll(all(mcpProvider));
    }
}
