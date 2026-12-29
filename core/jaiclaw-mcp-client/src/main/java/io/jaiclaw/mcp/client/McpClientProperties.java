package io.jaiclaw.mcp.client;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/**
 * Client-side MCP settings, bound from {@code jaiclaw.mcp-client.*}. The servers
 * themselves are configured under {@code jaiclaw.mcp-servers.<name>}.
 *
 * <pre>
 * jaiclaw:
 *   mcp-client:
 *     enabled: true                 # connect to jaiclaw.mcp-servers.* at startup
 *     default-tool-profiles: [coding]
 *     reconnect:
 *       enabled: true
 *       initial-delay: 2s
 *       max-delay: 1m
 *       max-attempts: 0             # 0 = keep trying
 * </pre>
 *
 * @param enabled             connect to configured servers (the {@code McpServerRegistry}
 *                            bean is created either way, so gateway MCP hosting is unaffected)
 * @param defaultToolProfiles profiles for bridged tools when a server sets no {@code profiles}
 *                            (default {@code [coding]}; FULL always applies)
 * @param reconnect           background retry for servers that are down at startup
 */
@ConfigurationProperties(prefix = "jaiclaw.mcp-client")
public record McpClientProperties(Boolean enabled, List<String> defaultToolProfiles, Reconnect reconnect) {

    public McpClientProperties {
        if (enabled == null) enabled = Boolean.TRUE;
        if (defaultToolProfiles == null || defaultToolProfiles.isEmpty()) {
            defaultToolProfiles = List.of("coding");
        }
        if (reconnect == null) reconnect = new Reconnect(null, null, null, null);
    }

    public record Reconnect(Boolean enabled, Duration initialDelay, Duration maxDelay, Integer maxAttempts) {
        public Reconnect {
            if (enabled == null) enabled = Boolean.TRUE;
            if (initialDelay == null) initialDelay = Duration.ofSeconds(2);
            if (maxDelay == null) maxDelay = Duration.ofMinutes(1);
            if (maxAttempts == null) maxAttempts = 0;
        }

        public McpReconnectPolicy toPolicy() {
            return new McpReconnectPolicy(enabled, initialDelay, maxDelay, maxAttempts);
        }
    }
}
