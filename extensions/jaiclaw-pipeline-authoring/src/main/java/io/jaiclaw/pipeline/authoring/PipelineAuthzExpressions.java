package io.jaiclaw.pipeline.authoring;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Objects;

/**
 * Holder bean referenced from {@code @PreAuthorize} SpEL expressions
 * on the Phase 3 deployment endpoints. Keeps the SpEL string on each
 * annotation short and testable — each method just returns
 * {@code true} / {@code false} for whether the current principal is
 * authorised for that role.
 *
 * <p>The four Studio roles come from {@link PipelineAuthoringProperties.Roles}
 * config keys. Bean is registered as {@code pipelineAuthzExpressions} —
 * that's the exact name every {@code @PreAuthorize} expression uses.
 *
 * <p><b>Decision table</b> (2.0.0, SEV-005):
 * <ul>
 *   <li>No principal, an unauthenticated principal, or an
 *       {@code AnonymousAuthenticationToken} — deny, whatever the role config.
 *       Under {@code jaiclaw.security.mode=none} every caller is anonymous, so
 *       the Studio endpoints answer 403.</li>
 *   <li>Role blank (the default) and an authenticated principal — allow. This
 *       lets adopters roll the module out before designing a role hierarchy.</li>
 *   <li>Role set and the authenticated principal holds it — allow; lacks it —
 *       deny.</li>
 *   <li>Method security inactive (Spring Security absent, or present without
 *       {@code @EnableMethodSecurity}) — the annotations are inert and none of
 *       these methods is invoked. {@code MethodSecurityGateCheck} logs a startup
 *       WARN naming the routes that are open in that case.</li>
 * </ul>
 */
public class PipelineAuthzExpressions {

    private final PipelineAuthoringProperties.Roles roles;

    public PipelineAuthzExpressions(PipelineAuthoringProperties.Roles roles) {
        this.roles = roles == null ? PipelineAuthoringProperties.Roles.DEFAULT : roles;
    }

    public boolean viewer()   { return isAuthorized(roles.viewer()); }
    public boolean author()   { return isAuthorized(roles.author()); }
    public boolean deployer() { return isAuthorized(roles.deployer()); }
    public boolean runner()   { return isAuthorized(roles.runner()); }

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
