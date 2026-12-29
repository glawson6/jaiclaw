package io.jaiclaw.messaging.security;

import io.jaiclaw.core.tenant.AuthenticatedTenantSupplier;
import io.jaiclaw.core.tenant.TenantContext;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * Reads the caller from Spring Security's {@link SecurityContextHolder}.
 *
 * <p>Only an authenticated, non-anonymous {@link Authentication} counts. The tenant comes
 * from {@link AuthenticatedTenantSupplier} (which reads {@code JaiClawAuthentication})
 * when one is available — never from request headers.
 *
 * <p>Referenced only after a classpath check, so this module still loads without Spring
 * Security (and then refuses every call).
 */
public class SpringSecurityMessagingCallerResolver implements MessagingCallerResolver {

    private final AuthenticatedTenantSupplier tenantSupplier;

    /** @param tenantSupplier source of the principal's tenant; may be {@code null} */
    public SpringSecurityMessagingCallerResolver(AuthenticatedTenantSupplier tenantSupplier) {
        this.tenantSupplier = tenantSupplier;
    }

    @Override
    public Optional<MessagingCaller> currentCaller() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            return Optional.empty();
        }
        String name = auth.getName();
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        Set<String> authorities = new LinkedHashSet<>();
        for (GrantedAuthority granted : auth.getAuthorities()) {
            if (granted.getAuthority() != null) {
                authorities.add(granted.getAuthority());
            }
        }
        String tenantId = tenantSupplier == null ? null
                : tenantSupplier.currentTenant().map(TenantContext::getTenantId).orElse(null);
        return Optional.of(new MessagingCaller(name, tenantId, authorities));
    }
}
