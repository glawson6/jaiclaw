package io.jaiclaw.config.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.env.Environment;
import org.springframework.core.env.EnvironmentCapable;
import org.springframework.util.ClassUtils;

import java.util.List;
import java.util.Objects;

/**
 * Startup check for routes whose only authorization is a {@code @PreAuthorize}
 * role gate ({@code AdminAuthzExpressions}, {@code GdprAuthzExpressions},
 * {@code PipelineAuthzExpressions}).
 *
 * <p>A role gate is enforced only when Spring Security's method security is
 * active. When it is not — Spring Security absent from the classpath, or present
 * without {@code @EnableMethodSecurity} (no {@code jaiclaw-security} module) — the
 * annotations are silently inert and the routes are reachable by any caller that
 * reaches the port. That is the one case in which a gated route is open, so it is
 * announced at WARN, naming the routes.
 *
 * <p>Under {@code jaiclaw.security.mode=none} the opposite happens: every caller is
 * anonymous, and an anonymous caller never passes a role gate (a blank role means
 * "any <em>authenticated</em> principal"), so the routes refuse every request. That
 * is also announced at WARN so the resulting 403s are not a mystery.
 *
 * <p>Uses only Spring core types and class-name probes, so it loads without Spring
 * Security on the classpath.
 */
public class MethodSecurityGateCheck implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(MethodSecurityGateCheck.class);

    /** Probe class: present whenever spring-security-core is on the classpath. */
    static final String SECURITY_CONTEXT_HOLDER =
            "org.springframework.security.core.context.SecurityContextHolder";

    /**
     * Bean registered by {@code @EnableMethodSecurity} (Spring Security 6/7
     * {@code PrePostMethodSecurityConfiguration}). Its presence means
     * {@code @PreAuthorize} is enforced.
     */
    static final String PRE_AUTHORIZE_INTERCEPTOR_BEAN = "preAuthorizeAuthorizationMethodInterceptor";

    /** Outcome of the check — returned for tests, logged for operators. */
    public enum Status {
        /** The guarded controller is not registered, so there is nothing to report. */
        NOT_REGISTERED,
        /** Method security is active and callers can authenticate. */
        ENFORCED,
        /** Spring Security is not on the classpath: the gates are inert, routes are open. */
        INERT_NO_SPRING_SECURITY,
        /** Spring Security is present but method security is not enabled: routes are open. */
        INERT_NO_METHOD_SECURITY,
        /** {@code jaiclaw.security.mode=none}: every caller is anonymous, routes deny all. */
        DENY_ALL_ANONYMOUS_MODE
    }

    private final Class<?> guardedController;
    private final String component;
    private final List<String> gatedRoutes;
    private final ListableBeanFactory beanFactory;

    /**
     * @param guardedController the controller carrying the {@code @PreAuthorize} gates;
     *                          the check reports nothing when no bean of this type exists
     * @param gatedRoutes       the routes guarded by the role gate, e.g. {@code "DELETE /api/gdpr/subject/{id}"}
     * @param beanFactory       the application context, used to detect method security and read the environment
     */
    public MethodSecurityGateCheck(Class<?> guardedController, List<String> gatedRoutes,
                                   ListableBeanFactory beanFactory) {
        this.guardedController = Objects.requireNonNull(guardedController, "guardedController");
        this.component = guardedController.getSimpleName();
        this.gatedRoutes = List.copyOf(gatedRoutes);
        this.beanFactory = Objects.requireNonNull(beanFactory, "beanFactory");
    }

    @Override
    public void afterSingletonsInstantiated() {
        check();
    }

    /** Evaluates and logs the gate status. Public for tests. */
    public Status check() {
        Status status = evaluate();
        switch (status) {
            case INERT_NO_SPRING_SECURITY -> log.warn(
                    "{}: Spring Security is not on the classpath, so the @PreAuthorize role gates are "
                            + "INERT and these routes are open to any caller that can reach the port: {}. "
                            + "Add jaiclaw-security (api-key, jwt or oidc mode) to enforce them.",
                    component, gatedRoutes);
            case INERT_NO_METHOD_SECURITY -> log.warn(
                    "{}: Spring Security is on the classpath but method security is not enabled "
                            + "(no @EnableMethodSecurity — jaiclaw-security not configured), so the "
                            + "@PreAuthorize role gates are INERT and these routes are open to any caller "
                            + "that passes the HTTP filter chain: {}. Add jaiclaw-security or enable "
                            + "@EnableMethodSecurity to enforce them.",
                    component, gatedRoutes);
            case DENY_ALL_ANONYMOUS_MODE -> log.warn(
                    "{}: jaiclaw.security.mode=none — every caller is anonymous and an anonymous caller "
                            + "never passes a role gate, so these routes will answer 403 to every request: {}. "
                            + "Use jaiclaw.security.mode=api-key, jwt or oidc to reach them.",
                    component, gatedRoutes);
            case NOT_REGISTERED -> log.debug("{} not registered; no role-gate check needed", component);
            case ENFORCED -> log.debug("{}: @PreAuthorize role gates enforced on {}", component, gatedRoutes);
        }
        return status;
    }

    Status evaluate() {
        if (beanFactory.getBeanNamesForType(guardedController, true, false).length == 0) {
            return Status.NOT_REGISTERED;
        }
        if (!springSecurityPresent()) {
            return Status.INERT_NO_SPRING_SECURITY;
        }
        if (!beanFactory.containsBean(PRE_AUTHORIZE_INTERCEPTOR_BEAN)) {
            return Status.INERT_NO_METHOD_SECURITY;
        }
        String mode = securityMode();
        if ("none".equalsIgnoreCase(mode)) {
            return Status.DENY_ALL_ANONYMOUS_MODE;
        }
        return Status.ENFORCED;
    }

    /** Overridable for tests — the config module's own test classpath has no Spring Security. */
    boolean springSecurityPresent() {
        return ClassUtils.isPresent(SECURITY_CONTEXT_HOLDER, MethodSecurityGateCheck.class.getClassLoader());
    }

    private String securityMode() {
        if (beanFactory instanceof EnvironmentCapable environmentCapable) {
            Environment environment = environmentCapable.getEnvironment();
            return environment.getProperty("jaiclaw.security.mode", "api-key").trim();
        }
        return "api-key";
    }
}
