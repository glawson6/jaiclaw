package io.jaiclaw.mcp.client;

import java.time.Duration;

/**
 * Background reconnect policy for MCP servers that are unreachable at startup.
 * Delay starts at {@code initialDelay} and doubles up to {@code maxDelay}.
 *
 * @param enabled      retry at all
 * @param initialDelay delay before the first retry
 * @param maxDelay     cap for the exponential backoff
 * @param maxAttempts  total attempts including the first one; 0 = unlimited
 */
public record McpReconnectPolicy(boolean enabled, Duration initialDelay, Duration maxDelay, int maxAttempts) {

    public static final McpReconnectPolicy DISABLED =
            new McpReconnectPolicy(false, Duration.ofSeconds(2), Duration.ofMinutes(1), 1);

    public McpReconnectPolicy {
        if (initialDelay == null || initialDelay.isNegative() || initialDelay.isZero()) {
            initialDelay = Duration.ofSeconds(2);
        }
        if (maxDelay == null || maxDelay.compareTo(initialDelay) < 0) {
            maxDelay = initialDelay.compareTo(Duration.ofMinutes(1)) > 0 ? initialDelay : Duration.ofMinutes(1);
        }
        if (maxAttempts < 0) maxAttempts = 0;
    }

    /** The delay after {@code current}: doubled, capped at {@link #maxDelay()}. */
    public Duration nextDelay(Duration current) {
        Duration doubled = current.multipliedBy(2);
        return doubled.compareTo(maxDelay) > 0 ? maxDelay : doubled;
    }
}
