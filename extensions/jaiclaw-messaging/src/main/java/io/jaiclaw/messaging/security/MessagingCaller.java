package io.jaiclaw.messaging.security;

import java.util.Objects;
import java.util.Set;

/**
 * The authenticated caller of a messaging MCP tool.
 *
 * @param principal   caller identity — key name, JWT subject or OIDC {@code sub}; never blank
 * @param tenantId    the tenant the caller's credentials are bound to, or {@code null} when
 *                    they carry none (single-tenant mode)
 * @param authorities granted authorities, as strings
 */
public record MessagingCaller(String principal, String tenantId, Set<String> authorities) {
    public MessagingCaller {
        Objects.requireNonNull(principal, "principal");
        if (principal.isBlank()) {
            throw new IllegalArgumentException("principal must not be blank");
        }
        authorities = authorities == null ? Set.of() : Set.copyOf(authorities);
    }
}
