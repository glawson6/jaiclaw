package io.jaiclaw.gateway.mcp.transport;

import io.jaiclaw.core.mcp.McpToolDefinition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * Parses the {@code result} of an MCP {@code tools/list} response, shared by the
 * stdio, SSE and HTTP providers. A malformed entry (not an object, or with a
 * missing / blank / non-string {@code name}) is skipped with a WARN instead of
 * failing the whole connection.
 */
final class McpToolListParser {

    private static final Logger log = LoggerFactory.getLogger(McpToolListParser.class);

    private McpToolListParser() {}

    static List<McpToolDefinition> parse(String serverName, JsonNode result, ObjectMapper mapper) {
        List<McpToolDefinition> out = new ArrayList<>();
        JsonNode tools = result == null ? null : result.get("tools");
        if (tools == null || !tools.isArray()) {
            return out;
        }
        int index = 0;
        for (JsonNode tool : tools) {
            JsonNode nameNode = tool == null || !tool.isObject() ? null : tool.get("name");
            if (nameNode == null || !nameNode.isString() || nameNode.asText().isBlank()) {
                log.warn("MCP server '{}': skipping malformed tools/list entry #{} (missing or blank name)",
                        serverName, index);
                index++;
                continue;
            }
            JsonNode descNode = tool.get("description");
            String desc = descNode != null && descNode.isString() ? descNode.asText() : "";
            String schema = tool.has("inputSchema") ? mapper.writeValueAsString(tool.get("inputSchema")) : "{}";
            out.add(new McpToolDefinition(nameNode.asText(), desc, schema));
            index++;
        }
        return out;
    }
}
