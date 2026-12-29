package io.jaiclaw.pipeline.web;

import org.springframework.util.ClassUtils;

/**
 * What the HTTP trigger needs to know about the authenticated caller beyond
 * its tenant: whether it holds a given authority, and a name to log.
 *
 * <p>An interface rather than a direct Spring Security call because
 * {@code spring-security-core} is an optional dependency of this module.
 * {@link #detect()} returns the Spring Security implementation when the
 * class is on the classpath and {@link #none()} otherwise — with no security
 * stack nobody can hold the tenant-override role, which is the fail-closed
 * answer.
 *
 * <p>1.5.0 (SEV-001).
 */
public interface CallerAuthorities {

    /**
     * True when the current caller holds {@code role}. Implementations match
     * both the bare value and its {@code ROLE_}-prefixed form, because the
     * API-key filter grants the configured role verbatim while the JWT filter
     * prefixes {@code ROLE_}.
     */
    boolean hasRole(String role);

    /** Name of the current principal for log lines; never null. */
    String principalName();

    /** No security stack: nobody holds any role. */
    static CallerAuthorities none() {
        return NoCallerAuthorities.INSTANCE;
    }

    /** Spring Security when it is on the classpath, otherwise {@link #none()}. */
    static CallerAuthorities detect() {
        if (ClassUtils.isPresent(
                "org.springframework.security.core.context.SecurityContextHolder",
                CallerAuthorities.class.getClassLoader())) {
            return new SpringSecurityCallerAuthorities();
        }
        return none();
    }

    /** Singleton for the "no security stack" case. */
    final class NoCallerAuthorities implements CallerAuthorities {
        static final NoCallerAuthorities INSTANCE = new NoCallerAuthorities();

        private NoCallerAuthorities() {}

        @Override
        public boolean hasRole(String role) {
            return false;
        }

        @Override
        public String principalName() {
            return "anonymous";
        }
    }
}
