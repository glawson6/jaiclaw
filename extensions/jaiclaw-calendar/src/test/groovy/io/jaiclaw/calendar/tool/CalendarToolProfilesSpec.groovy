package io.jaiclaw.calendar.tool

import io.jaiclaw.calendar.config.CalendarProperties
import io.jaiclaw.calendar.service.CalendarService
import io.jaiclaw.calendar.util.CalendarEventValidator
import io.jaiclaw.core.tool.ToolCallback
import io.jaiclaw.core.tool.ToolContext
import io.jaiclaw.core.tool.ToolDefinition
import io.jaiclaw.core.tool.ToolProfile
import io.jaiclaw.core.tool.ToolResult
import tools.jackson.databind.ObjectMapper
import spock.lang.Specification
import spock.lang.Unroll

/**
 * 2.0.0: calendar / reminder tools are tagged by base name so the default MINIMAL
 * profile sees the read tools, MESSAGING and CODING see the write tools too, and
 * an unknown name stays FULL-only.
 */
class CalendarToolProfilesSpec extends Specification {

    static final Set<ToolProfile> READ = [ToolProfile.MINIMAL, ToolProfile.WEBHOOK_SAFE,
                                          ToolProfile.MESSAGING, ToolProfile.CODING] as Set
    static final Set<ToolProfile> WRITE = [ToolProfile.MESSAGING, ToolProfile.CODING] as Set

    @Unroll
    def "read tool #name is tagged MINIMAL, WEBHOOK_SAFE, MESSAGING, CODING"() {
        expect:
        CalendarToolProfiles.forTool(name) == READ
        CalendarToolProfiles.forTool("calendar_" + name) == READ

        where:
        name << ["list_events", "get_event", "get_available_slots", "list_calendars", "time_lookup",
                 "list_reminders", "get_reminder", "list_due_reminders", "list_open_tasks"]
    }

    @Unroll
    def "write tool #name is tagged MESSAGING, CODING only"() {
        expect:
        CalendarToolProfiles.forTool(name) == WRITE
        CalendarToolProfiles.forTool("calendar_" + name) == WRITE

        where:
        name << ["create_event", "update_event", "delete_event", "create_calendar",
                 "create_reminder", "update_reminder", "delete_reminder",
                 "complete_task", "snooze_reminder", "ack_reminder"]
    }

    def "the published lists are exactly the decided ones"() {
        expect:
        CalendarToolProfiles.READ_TOOLS.size() == 9
        CalendarToolProfiles.WRITE_TOOLS.size() == 10
        CalendarToolProfiles.READ_TOOLS.intersect(CalendarToolProfiles.WRITE_TOOLS).isEmpty()
    }

    def "an extra configurable prefix is stripped before calendar_"() {
        expect:
        CalendarToolProfiles.forTool("calsrv__list_reminders", "calsrv__") == READ
        CalendarToolProfiles.forTool("calsrv__calendar_create_event", "calsrv__") == WRITE
        CalendarToolProfiles.forTool("CALSRV__Snooze_Reminder", "calsrv__") == WRITE
        // the prefix is only stripped when present
        CalendarToolProfiles.forTool("list_reminders", "calsrv__") == READ
    }

    @Unroll
    def "unknown name '#name' stays FULL-only"() {
        expect:
        CalendarToolProfiles.forTool(name) == [ToolProfile.FULL] as Set

        where:
        name << ["purge_everything", "calendar_export_all", "", null, "list_reminders_v2",
                 "other_list_events"]
    }

    def "withProfiles re-tags a FULL-default definition and keeps every other component"() {
        given:
        ToolDefinition original = new ToolDefinition("calendar_list_reminders", "d", "Calendar", '{}')
                .withKeywords(["k"] as Set).withSource("mcp")

        when:
        ToolDefinition tagged = CalendarToolProfiles.withProfiles(original)

        then:
        tagged.profiles() == READ
        tagged.name() == original.name()
        tagged.description() == original.description()
        tagged.section() == original.section()
        tagged.inputSchema() == original.inputSchema()
        tagged.keywords() == ["k"] as Set
        tagged.source() == "mcp"
        tagged.isAvailableIn(ToolProfile.MINIMAL)
    }

    def "withProfiles leaves explicitly chosen profiles alone"() {
        given:
        ToolDefinition explicit = new ToolDefinition("calendar_delete_event", "d", "Calendar", '{}',
                [ToolProfile.CODING] as Set)

        expect:
        CalendarToolProfiles.withProfiles(explicit).is(explicit)
    }

    def "withProfiles on an unknown tool returns it FULL-only"() {
        given:
        ToolDefinition unknown = new ToolDefinition("calendar_wipe", "d", "Calendar", '{}')

        expect:
        CalendarToolProfiles.withProfiles(unknown).profiles() == [ToolProfile.FULL] as Set
        !CalendarToolProfiles.withProfiles(unknown).isAvailableIn(ToolProfile.MESSAGING)
    }

    def "an AbstractCalendarTool subclass is tagged without editing the subclass"() {
        given:
        CalendarService service = Mock()
        CalendarProperties properties = CalendarProperties.defaults()
        ObjectMapper mapper = CalendarTools.createObjectMapper()

        when:
        StubTool read = new StubTool("calendar_list_reminders", service, properties, mapper)
        StubTool write = new StubTool("calendar_create_reminder", service, properties, mapper)
        StubTool unknown = new StubTool("calendar_unknown", service, properties, mapper)

        then: "a read tool is visible at the default MINIMAL profile"
        read.definition().isAvailableIn(ToolProfile.MINIMAL)
        read.definition().isAvailableIn(ToolProfile.WEBHOOK_SAFE)

        and: "a write tool is not, but MESSAGING sees it"
        !write.definition().isAvailableIn(ToolProfile.MINIMAL)
        !write.definition().isAvailableIn(ToolProfile.WEBHOOK_SAFE)
        write.definition().isAvailableIn(ToolProfile.MESSAGING)
        write.definition().isAvailableIn(ToolProfile.CODING)

        and: "FULL sees all three; nothing else sees the unknown one"
        [read, write, unknown].every { it.definition().isAvailableIn(ToolProfile.FULL) }
        !unknown.definition().isAvailableIn(ToolProfile.CODING)
    }

    def "every built-in calendar tool is visible at its decided profiles"() {
        given:
        CalendarProperties properties = CalendarProperties.defaults()
        List<ToolCallback> tools = CalendarTools.all(Mock(CalendarService), properties,
                CalendarTools.createObjectMapper(), new CalendarEventValidator(properties))
        Map<String, ToolDefinition> byName = tools.collectEntries { [it.definition().name(), it.definition()] }

        expect:
        ["calendar_list_events", "calendar_get_available_slots", "calendar_list_calendars",
         "calendar_time_lookup"].every { byName[it].profiles() == READ }
        ["calendar_create_event", "calendar_update_event", "calendar_delete_event",
         "calendar_create_calendar"].every { byName[it].profiles() == WRITE }
        tools.every { it.definition().profiles() != [ToolProfile.FULL] as Set }
    }

    static class StubTool extends AbstractCalendarTool {
        StubTool(String name, CalendarService service, CalendarProperties properties, ObjectMapper mapper) {
            super(new ToolDefinition(name, "stub", "Calendar", '{"type":"object","properties":{}}'),
                    service, properties, mapper)
        }

        @Override
        protected ToolResult doExecute(Map<String, Object> params, ToolContext context) {
            return new ToolResult.Success("ok")
        }
    }
}
