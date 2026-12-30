package io.jaiclaw.calendar.tool;

import io.jaiclaw.calendar.mcp.CalendarMcpToolProvider;
import io.jaiclaw.core.mcp.McpToolDefinition;
import io.jaiclaw.core.mcp.McpToolResult;
import io.jaiclaw.core.tenant.TenantContextHolder;
import io.jaiclaw.core.tool.ToolContext;
import io.jaiclaw.core.tool.ToolDefinition;
import io.jaiclaw.core.tool.ToolResult;
import io.jaiclaw.tools.ToolCatalog;
import io.jaiclaw.tools.builtin.AbstractBuiltinTool;

import java.util.Map;

/**
 * Registry tool that runs the identically-behaving MCP tool of {@link CalendarMcpToolProvider},
 * so the in-process ({@code reminder_*}, {@code calendar_*}) and MCP surfaces share one code
 * path, one input schema and one error message per failure. The caller's tenant comes from
 * {@link TenantContextHolder}; an {@code isError} MCP result becomes {@link ToolResult.Error}.
 */
public class McpDelegatingCalendarTool extends AbstractBuiltinTool {

    private final CalendarMcpToolProvider mcpProvider;
    private final String mcpToolName;

    public McpDelegatingCalendarTool(String registryName, McpToolDefinition mcpTool, CalendarMcpToolProvider mcpProvider) {
        // Tagged by the MCP tool's base name (registry names such as reminder_ack differ from it):
        // read tools are visible at MINIMAL, write tools from MESSAGING.
        super(ToolDefinition.builder()
                .name(registryName)
                .description(mcpTool.description())
                .section(ToolCatalog.SECTION_CALENDAR)
                .inputSchema(mcpTool.inputSchema())
                .profiles(CalendarToolProfiles.forTool(mcpTool.name()))
                .build());
        this.mcpProvider = mcpProvider;
        this.mcpToolName = mcpTool.name();
    }

    /** The MCP tool this registry tool runs. */
    public String mcpToolName() {
        return mcpToolName;
    }

    @Override
    protected ToolResult doExecute(Map<String, Object> params, ToolContext context) {
        McpToolResult result = mcpProvider.execute(mcpToolName, params, TenantContextHolder.get());
        return result.isError() ? new ToolResult.Error(result.content()) : new ToolResult.Success(result.content());
    }
}
