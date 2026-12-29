package io.jaiclaw.messaging.security;

import io.jaiclaw.messaging.config.MessagingMcpProperties;

import java.util.LinkedHashSet;
import java.util.Optional;

/**
 * A fixed caller, for the standalone {@code --stdio} launcher. stdio has no transport
 * authentication: the operator who starts the process vouches for it through
 * {@code jaiclaw.messaging.stdio.*}. Unconfigured, it resolves no caller.
 */
public class StaticMessagingCallerResolver implements MessagingCallerResolver {

    private final MessagingCaller caller;

    public StaticMessagingCallerResolver(MessagingMcpProperties.Stdio stdio) {
        this.caller = stdio != null && stdio.configured()
                ? new MessagingCaller(stdio.principal(), blankToNull(stdio.tenantId()),
                        new LinkedHashSet<>(stdio.roles()))
                : null;
    }

    @Override
    public Optional<MessagingCaller> currentCaller() {
        return Optional.ofNullable(caller);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
