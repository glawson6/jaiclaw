package io.jaiclaw.messaging.security;

import java.util.Optional;

/**
 * Resolves who is calling a messaging MCP tool.
 *
 * <p>Empty means "not authenticated", and every messaging tool refuses an empty caller.
 * The default implementation reads Spring Security's context; adopters with another
 * authentication scheme register their own bean.
 */
@FunctionalInterface
public interface MessagingCallerResolver {

    /** The authenticated caller on the current thread, or empty. Never an anonymous one. */
    Optional<MessagingCaller> currentCaller();

    /** A resolver that never finds a caller — used when Spring Security is absent. */
    static MessagingCallerResolver none() {
        return Optional::empty;
    }
}
