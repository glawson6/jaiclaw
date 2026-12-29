package io.jaiclaw.calendar.tool

import io.jaiclaw.calendar.config.CalendarProperties
import io.jaiclaw.calendar.service.CalendarService
import io.jaiclaw.calendar.util.CalendarEventValidator
import io.jaiclaw.core.tenant.DefaultTenantContext
import io.jaiclaw.core.tenant.TenantContextHolder
import io.jaiclaw.core.tool.ToolCallback
import io.jaiclaw.core.tool.ToolDefinition
import io.jaiclaw.core.tool.ToolResult
import reactor.core.publisher.Flux
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import spock.lang.Specification

/**
 * SEV-002: calendar agent tools act on the agent session's tenant. The model is
 * not offered a {@code tenantId} argument, and one it sends anyway is ignored.
 */
class CalendarToolTenancySpec extends Specification {

    CalendarService calendarService = Mock()
    CalendarProperties properties = CalendarProperties.defaults()
    ObjectMapper objectMapper = CalendarTools.createObjectMapper()

    def cleanup() {
        TenantContextHolder.clear()
    }

    def "no calendar tool advertises a tenantId argument"() {
        when:
        List<ToolCallback> tools = CalendarTools.all(
                calendarService, properties, objectMapper, new CalendarEventValidator(properties))

        then:
        tools.size() == 8
        tools.every { ToolCallback tool ->
            JsonNode schema = objectMapper.readTree(tool.definition().inputSchema())
            !schema.path("properties").has("tenantId") &&
                    !schema.path("required").any { it.asString() == "tenantId" }
        }
    }

    def "schema stripping keeps every other property, the required list and the definition metadata"() {
        given:
        ToolDefinition original = new ToolDefinition("calendar_x", "desc", "Calendar",
                '{"type":"object","properties":{"a":{"type":"string"},"tenantId":{"type":"string"}},' +
                        '"required":["a","tenantId"]}')

        when:
        ToolDefinition stripped = AbstractCalendarTool.withoutTenantArgument(original)
        JsonNode schema = objectMapper.readTree(stripped.inputSchema())

        then:
        schema.path("properties").has("a")
        !schema.path("properties").has("tenantId")
        schema.path("required").collect { it.asString() } == ["a"]
        stripped.name() == original.name()
        stripped.description() == original.description()
        stripped.section() == original.section()
        stripped.profiles() == original.profiles()
    }

    def "multi-tenant session: a model-supplied tenantId is ignored and the session tenant is used"() {
        given:
        TenantContextHolder.set(new DefaultTenantContext("tenant-a", "tenant-a"))
        ListCalendarsTool tool = new ListCalendarsTool(calendarService, properties, objectMapper)

        when:
        ToolResult result = tool.execute([tenantId: "tenant-b"], null)

        then:
        1 * calendarService.listCalendars("tenant-a") >> Flux.empty()
        0 * calendarService.listCalendars("tenant-b")
        result instanceof ToolResult.Success
    }

    def "event tools use the session tenant too"() {
        given:
        TenantContextHolder.set(new DefaultTenantContext("tenant-a", "tenant-a"))
        ListEventsTool tool = new ListEventsTool(calendarService, properties, objectMapper)

        when:
        ToolResult result = tool.execute(
                [startDate: "2026-12-01", endDate: "2026-12-31", tenantId: "tenant-b"], null)

        then:
        1 * calendarService.listEvents("tenant-a", _, _, _, _) >> Flux.empty()
        0 * calendarService.listEvents("tenant-b", _, _, _, _)
        result instanceof ToolResult.Success
    }

    def "single mode (no tenant context): a model-supplied tenantId is ignored and defaultTenantId is used"() {
        given:
        ListCalendarsTool tool = new ListCalendarsTool(calendarService, properties, objectMapper)

        when:
        tool.execute([tenantId: "tenant-b"], null)

        then:
        1 * calendarService.listCalendars(properties.defaultTenantId()) >> Flux.empty()
        0 * calendarService.listCalendars("tenant-b")
    }
}
