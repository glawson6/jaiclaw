package io.jaiclaw.pipeline.web;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * {@link CallerAuthorities} backed by the current {@link SecurityContextHolder}.
 * Only instantiated by {@link CallerAuthorities#detect()} once Spring Security
 * is known to be on the classpath.
 *
 * <p>2.0.0 (SEV-001).
 */
final class SpringSecurityCallerAuthorities implements CallerAuthorities {

    private static final String ROLE_PREFIX = "ROLE_";

    @Override
    public boolean hasRole(String role) {
        if (role == null || role.isBlank()) {
            return false;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return false;
        }
        String wanted = role.trim();
        String bare = wanted.startsWith(ROLE_PREFIX) ? wanted.substring(ROLE_PREFIX.length()) : wanted;
        String prefixed = ROLE_PREFIX + bare;
        for (GrantedAuthority authority : auth.getAuthorities()) {
            String granted = authority.getAuthority();
            if (bare.equals(granted) || prefixed.equals(granted)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String principalName() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getName() == null) {
            return "anonymous";
        }
        return auth.getName();
    }
}
