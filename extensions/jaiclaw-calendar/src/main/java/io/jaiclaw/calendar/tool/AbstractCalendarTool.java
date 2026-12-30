package io.jaiclaw.calendar.tool;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import io.jaiclaw.calendar.config.CalendarProperties;
import io.jaiclaw.calendar.service.CalendarService;
import io.jaiclaw.core.tenant.TenantContext;
import io.jaiclaw.core.tenant.TenantContextHolder;
import io.jaiclaw.core.tool.ToolContext;
import io.jaiclaw.core.tool.ToolDefinition;
import io.jaiclaw.core.tool.ToolResult;
import io.jaiclaw.tools.builtin.AbstractBuiltinTool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

/**
 * Base class for calendar tools providing common helpers.
 *
 * <p><b>Tenant (SEV-002, 1.5.0).</b> Calendar tools act on the tenant of the
 * agent session that called them, never on one the model names. Before 1.5.0
 * a {@code tenantId} tool argument was used verbatim, so a prompt-injected
 * message could read, create or delete another tenant's events. Now:
 * <ul>
 *   <li>{@code tenantId} is stripped from every subclass's published input
 *       schema here, so the model is never offered the argument;</li>
 *   <li>{@link #resolveTenantId(Map)} ignores a {@code tenantId} the model sends
 *       anyway (DEBUG log) and returns the session tenant from the thread's
 *       tenant context, falling back to {@code defaultTenantId} when there is
 *       none (single-tenant mode).</li>
 * </ul>
 * The MCP surface ({@code CalendarMcpToolProvider}) is separate and already
 * validates its argument against the caller's {@code TenantContext}.
 *
 * <p><b>Tool profiles (1.5.0).</b> The definition a subclass passes is re-tagged
 * by {@link CalendarToolProfiles#withProfiles(ToolDefinition)}: read tools are
 * visible from {@code MINIMAL} up, write tools from {@code MESSAGING} up, and a
 * name it does not know stays {@code FULL}-only. Subclasses keep using the
 * four-argument {@code ToolDefinition} constructor.
 */
public abstract class AbstractCalendarTool extends AbstractBuiltinTool {

    private static final Logger log = LoggerFactory.getLogger(AbstractCalendarTool.class);

    /** Tool argument that is no longer accepted from the model. */
    static final String TENANT_ARG = "tenantId";

    private static final ObjectMapper SCHEMA_MAPPER = JsonMapper.builder().build();

    protected final CalendarService calendarService;
    protected final CalendarProperties properties;
    protected final ObjectMapper objectMapper;

    protected AbstractCalendarTool(ToolDefinition definition, CalendarService calendarService,
                                   CalendarProperties properties, ObjectMapper objectMapper) {
        super(CalendarToolProfiles.withProfiles(withoutTenantArgument(definition)));
        this.calendarService = calendarService;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    /**
     * The tenant this call acts on: the calling session's. {@code params} is
     * consulted only to notice (and ignore) a model-supplied {@code tenantId}.
     */
    protected String resolveTenantId(Map<String, Object> params) {
        if (params != null && params.get(TENANT_ARG) != null) {
            log.debug("{} ignored a model-supplied tenantId; using the session tenant",
                    definition().name());
        }
        TenantContext ctx = TenantContextHolder.get();
        if (ctx != null && ctx.getTenantId() != null && !ctx.getTenantId().isBlank()) {
            return ctx.getTenantId();
        }
        return properties.defaultTenantId();
    }

    /**
     * Returns {@code definition} with {@code tenantId} removed from its input
     * schema's {@code properties} and {@code required}. Done centrally so each
     * tool's schema literal need not change.
     */
    static ToolDefinition withoutTenantArgument(ToolDefinition definition) {
        String schema = definition.inputSchema();
        if (schema == null || !schema.contains(TENANT_ARG)) {
            return definition;
        }
        JsonNode root = SCHEMA_MAPPER.readTree(schema);
        if (!(root instanceof ObjectNode rootObject)) {
            return definition;
        }
        if (rootObject.get("properties") instanceof ObjectNode props) {
            props.remove(TENANT_ARG);
        }
        if (rootObject.get("required") instanceof ArrayNode required) {
            for (int i = required.size() - 1; i >= 0; i--) {
                if (TENANT_ARG.equals(required.get(i).asString())) {
                    required.remove(i);
                }
            }
        }
        return new ToolDefinition(
                definition.name(),
                definition.description(),
                definition.section(),
                SCHEMA_MAPPER.writeValueAsString(rootObject),
                definition.profiles(),
                definition.deferred(),
                definition.keywords(),
                definition.source());
    }

    protected String resolveCalendarId(Map<String, Object> params) {
        Object calendarId = params.get("calendarId");
        if (calendarId != null && !calendarId.toString().isBlank()) {
            return calendarId.toString();
        }
        return properties.defaultCalendarName();
    }

    protected String toJson(Object value) throws JacksonException {
        return objectMapper.writeValueAsString(value);
    }

    protected ToolResult jsonSuccess(Map<String, Object> data) {
        try {
            return new ToolResult.Success(toJson(data));
        } catch (JacksonException e) {
            return new ToolResult.Error("JSON serialization failed: " + e.getMessage());
        }
    }
}
