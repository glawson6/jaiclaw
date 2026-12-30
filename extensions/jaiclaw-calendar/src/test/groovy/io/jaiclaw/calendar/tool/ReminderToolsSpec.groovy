package io.jaiclaw.calendar.tool

import io.jaiclaw.calendar.config.CalendarProperties
import io.jaiclaw.calendar.mcp.CalendarMcpToolProvider
import io.jaiclaw.calendar.provider.InMemoryCalendarProvider
import io.jaiclaw.calendar.provider.InMemoryReminderProvider
import io.jaiclaw.calendar.service.CalendarService
import io.jaiclaw.calendar.service.ReminderService
import io.jaiclaw.calendar.util.CalendarEventValidator
import io.jaiclaw.core.tool.ToolResult
import io.jaiclaw.tools.ToolCatalog
import io.jaiclaw.tools.ToolRegistry
import spock.lang.Specification

import java.time.Instant

class ReminderToolsSpec extends Specification {

    CalendarMcpToolProvider mcp

    def setup() {
        def properties = CalendarProperties.defaults()
        def calendarProvider = new InMemoryCalendarProvider()
        def reminderService = new ReminderService(new InMemoryReminderProvider(), calendarProvider)
        mcp = new CalendarMcpToolProvider(new CalendarService(calendarProvider, reminderService), reminderService,
                properties, new CalendarEventValidator(properties), CalendarTools.createObjectMapper())
    }

    def "registry tools mirror the MCP reminder and task tools"() {
        given:
        def registry = new ToolRegistry()

        when:
        ReminderTools.registerAll(registry, mcp)
        def tools = ReminderTools.all(mcp)

        then:
        tools*.definition()*.name() == ['reminder_create', 'reminder_list', 'reminder_list_due', 'reminder_get',
                                        'reminder_update', 'reminder_delete', 'reminder_ack', 'reminder_snooze',
                                        'calendar_get_event', 'calendar_complete_task', 'calendar_list_open_tasks']
        registry.size() == 11
        tools.every { it.definition().section() == ToolCatalog.SECTION_CALENDAR }
        tools.every { t ->
            def mcpDef = mcp.getTools().find { it.name() == ((McpDelegatingCalendarTool) t).mcpToolName() }
            t.definition().inputSchema() == mcpDef.inputSchema()
        }
        !tools*.definition()*.name().any { it.contains('sent') }
    }

    def "a registry tool runs the MCP tool; MCP errors become ToolResult.Error"() {
        given:
        def tools = ReminderTools.all(mcp).collectEntries { [(it.definition().name()): it] }

        when:
        def created = tools.reminder_create.execute([title: 'Water plants', fireAt: Instant.now().plusSeconds(3600).toString()], null)
        def missing = tools.reminder_get.execute([reminderId: 'nope'], null)

        then:
        created instanceof ToolResult.Success
        ((ToolResult.Success) created).content().contains('Water plants')
        missing instanceof ToolResult.Error
        ((ToolResult.Error) missing).message() == 'Reminder not found: nope'
    }

    def "without a reminder service only the task tools are offered"() {
        given:
        def properties = CalendarProperties.defaults()
        def bare = new CalendarMcpToolProvider(new CalendarService(new InMemoryCalendarProvider()), properties,
                new CalendarEventValidator(properties), CalendarTools.createObjectMapper())

        expect:
        ReminderTools.all(bare)*.definition()*.name() == ['calendar_get_event', 'calendar_complete_task', 'calendar_list_open_tasks']
    }
}
