package io.jaiclaw.mcp.client;

import io.jaiclaw.config.JaiClawProperties;
import io.jaiclaw.config.McpServerProperties.McpServerEntry;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Resolves the configured MCP servers.
 *
 * <p>{@code McpServerProperties} is a record with a single {@code servers} map, so
 * through {@link JaiClawProperties} it only binds the nested form
 * {@code jaiclaw.mcp-servers.servers.<name>.*}. Every example and doc uses the flat
 * form {@code jaiclaw.mcp-servers.<name>.*}, which that record silently ignores.
 * This resolver accepts both: the nested entries from {@code JaiClawProperties}
 * plus the flat entries bound directly from the {@link Environment}
 * (the reserved key {@code servers} is skipped). Nested wins on a name clash.
 */
public final class McpServerEntries {

    private static final String PREFIX = "jaiclaw.mcp-servers";
    private static final String NESTED_KEY = "servers";

    private McpServerEntries() {}

    public static Map<String, McpServerEntry> resolve(Environment environment, JaiClawProperties properties) {
        Map<String, McpServerEntry> out = new LinkedHashMap<>();
        if (properties != null && properties.mcpServers() != null) {
            out.putAll(properties.mcpServers().servers());
        }
        if (environment != null) {
            Binder.get(environment)
                    .bind(PREFIX, Bindable.mapOf(String.class, McpServerEntry.class))
                    .ifBound(flat -> flat.forEach((name, entry) -> {
                        if (!NESTED_KEY.equals(name) && entry != null) {
                            out.putIfAbsent(name, entry);
                        }
                    }));
        }
        return out;
    }
}
