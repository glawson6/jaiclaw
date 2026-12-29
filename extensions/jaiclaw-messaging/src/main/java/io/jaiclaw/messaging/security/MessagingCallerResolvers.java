package io.jaiclaw.messaging.security;

import io.jaiclaw.core.tenant.AuthenticatedTenantSupplier;
import org.springframework.util.ClassUtils;

/** Picks the default {@link MessagingCallerResolver} for the classpath. */
public final class MessagingCallerResolvers {

    static final String SECURITY_CONTEXT_HOLDER =
            "org.springframework.security.core.context.SecurityContextHolder";

    private MessagingCallerResolvers() {
    }

    /**
     * Spring Security's context when Spring Security is present, otherwise a resolver that
     * never finds a caller (so every messaging tool is refused).
     */
    public static MessagingCallerResolver detect(AuthenticatedTenantSupplier tenantSupplier) {
        if (ClassUtils.isPresent(SECURITY_CONTEXT_HOLDER, MessagingCallerResolvers.class.getClassLoader())) {
            return new SpringSecurityMessagingCallerResolver(tenantSupplier);
        }
        return MessagingCallerResolver.none();
    }
}
