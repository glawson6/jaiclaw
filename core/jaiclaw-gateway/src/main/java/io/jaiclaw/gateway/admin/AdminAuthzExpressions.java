package io.jaiclaw.gateway.admin;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Objects;

/**
 * Holder bean referenced from {@code @PreAuthorize} SpEL on the
 * {@link AdminController}. Mirrors the pattern used by
 * {@code PipelineAuthzExpressions} and {@code GdprAuthzExpressions}.
 * Bean is registered as {@code adminAuthzExpressions} — that's the exact
 * name the {@code @PreAuthorize} expression uses.
 *
 * <p><b>Decision table</b> (2.0.0, SEV-005):
 * <ul>
 *   <li>No principal, an unauthenticated principal, or an
 *       {@code AnonymousAuthenticationToken} — deny, whatever the role config.
 *       Under {@code jaiclaw.security.mode=none} every caller is anonymous, so
 *       the admin endpoints answer 403.</li>
 *   <li>Role blank (the default) and an authenticated principal — allow.</li>
 *   <li>Role set and the authenticated principal holds it — allow; lacks it —
 *       deny.</li>
 *   <li>Method security inactive (Spring Security absent, or present without
 *       {@code @EnableMethodSecurity}) — the {@code @PreAuthorize} annotation is
 *       inert and this bean is never invoked. {@code MethodSecurityGateCheck}
 *       logs a startup WARN naming the routes that are open in that case.</li>
 * </ul>
 */
public class AdminAuthzExpressions {

    private final AdminAuthzProperties.Roles roles;

    public AdminAuthzExpressions(AdminAuthzProperties.Roles roles) {
        this.roles = roles == null ? AdminAuthzProperties.Roles.defaults() : roles;
    }

    /** Authorises all destructive and read admin endpoints. */
    public boolean admin() {
        return isAuthorized(roles.admin());
    }

    /**
     * True when the current principal is a real, authenticated caller and —
     * when {@code authority} is non-blank — holds that authority.
     *
     * <p>A blank authority means "any authenticated principal", never "anyone".
     * Before 2.0.0 the blank check returned {@code true} before the
     * {@code SecurityContext} was consulted, which admitted anonymous callers
     * (SEV-005). An {@link AnonymousAuthenticationToken} — what Spring Security's
     * anonymous filter installs under {@code jaiclaw.security.mode=none} and on
     * {@code permitAll} routes — reports {@code isAuthenticated() == true}, so it
     * is rejected explicitly.
     */
    static boolean isAuthorized(String authority) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            return false;
        }
        if (authority == null || authority.isBlank()) {
            return true;
        }
        for (GrantedAuthority granted : auth.getAuthorities()) {
            if (Objects.equals(granted.getAuthority(), authority)) {
                return true;
            }
        }
        return false;
    }
}
