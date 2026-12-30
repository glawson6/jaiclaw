package io.jaiclaw.pipeline.web;

import io.jaiclaw.core.tenant.AuthenticatedTenantSupplier;
import io.jaiclaw.core.tenant.TenantContext;
import io.jaiclaw.core.tenant.TenantGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;

/**
 * Decides which tenant an HTTP-triggered pipeline runs as (SEV-001).
 *
 * <p>Before 2.0.0 the controller ran the pipeline as whatever tenant the
 * caller named in {@code X-Tenant-Id} or the body's {@code tenantId}. The
 * effective tenant now comes from the authenticated principal:
 *
 * <ul>
 *   <li><b>SINGLE mode</b> (or no {@link TenantGuard} wired): no validation —
 *       the caller-supplied value, if any, is passed through exactly as
 *       before. There is only one tenant, so there is nothing to cross.</li>
 *   <li><b>MULTI mode</b>: the caller's own tenant is read from
 *       {@link AuthenticatedTenantSupplier} (the validated
 *       {@code JaiClawAuthentication}), falling back to the thread's
 *       {@link TenantGuard} context. A supplied tenant equal to the caller's
 *       own is allowed. A different one is allowed only when the caller holds
 *       the configured {@code tenantOverrideRole}; blank (the default) means
 *       nobody may override. Everything else is denied, as is a request with
 *       no tenant at all.</li>
 * </ul>
 *
 * <p>Denials are logged at WARN with the principal name and both tenant ids;
 * the HTTP response stays generic.
 *
 * <p>2.0.0.
 */
public final class PipelineTriggerTenantPolicy {

    private static final Logger log = LoggerFactory.getLogger(PipelineTriggerTenantPolicy.class);

    /** Outcome: {@code allowed} plus the tenant to run as (null in SINGLE mode with none supplied). */
    public record Decision(boolean allowed, String tenantId) {
        static Decision allow(String tenantId) {
            return new Decision(true, tenantId);
        }

        static Decision deny() {
            return new Decision(false, null);
        }
    }

    private final TenantGuard tenantGuard;
    private final AuthenticatedTenantSupplier authenticatedTenantSupplier;
    private final CallerAuthorities callerAuthorities;
    private final String tenantOverrideRole;

    private PipelineTriggerTenantPolicy(Builder builder) {
        this.tenantGuard = builder.tenantGuard;
        this.authenticatedTenantSupplier = builder.authenticatedTenantSupplier;
        this.callerAuthorities = builder.callerAuthorities != null
                ? builder.callerAuthorities
                : CallerAuthorities.none();
        this.tenantOverrideRole = builder.tenantOverrideRole == null
                ? ""
                : builder.tenantOverrideRole.trim();
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Pre-2.0.0 behaviour: pass the caller-supplied tenant through unchecked. SINGLE mode only. */
    public static PipelineTriggerTenantPolicy singleTenant() {
        return builder().build();
    }

    /**
     * @param requestedTenant the tenant named by the caller (header first, then body);
     *                        null or blank when none was supplied
     */
    public Decision resolve(String requestedTenant) {
        String requested = (requestedTenant == null || requestedTenant.isBlank()) ? null : requestedTenant;

        if (tenantGuard == null || !tenantGuard.isMultiTenant()) {
            return Decision.allow(requested);
        }

        String own = authenticatedTenant();
        if (requested == null) {
            if (own != null) {
                return Decision.allow(own);
            }
            log.warn("Pipeline trigger denied: principal '{}' has no tenant and named none "
                    + "(multi-tenant mode)", callerAuthorities.principalName());
            return Decision.deny();
        }
        if (requested.equals(own)) {
            return Decision.allow(own);
        }
        if (!tenantOverrideRole.isEmpty() && callerAuthorities.hasRole(tenantOverrideRole)) {
            log.info("Pipeline trigger tenant override: principal '{}' (tenant '{}') runs as tenant '{}' "
                            + "via role '{}'",
                    callerAuthorities.principalName(), own, requested, tenantOverrideRole);
            return Decision.allow(requested);
        }
        log.warn("Pipeline trigger denied: principal '{}' (tenant '{}') requested tenant '{}' "
                        + "without the tenant-override role",
                callerAuthorities.principalName(), own, requested);
        return Decision.deny();
    }

    private String authenticatedTenant() {
        if (authenticatedTenantSupplier != null) {
            Optional<TenantContext> fromPrincipal = authenticatedTenantSupplier.currentTenant();
            if (fromPrincipal.isPresent() && fromPrincipal.get().getTenantId() != null) {
                return fromPrincipal.get().getTenantId();
            }
        }
        try {
            return tenantGuard.requireTenantIfMulti();
        } catch (IllegalStateException noContext) {
            return null;
        }
    }

    public static final class Builder {
        private TenantGuard tenantGuard;
        private AuthenticatedTenantSupplier authenticatedTenantSupplier;
        private CallerAuthorities callerAuthorities;
        private String tenantOverrideRole;

        private Builder() {}

        /** Null means SINGLE-mode behaviour (no validation). */
        public Builder tenantGuard(TenantGuard tenantGuard) {
            this.tenantGuard = tenantGuard;
            return this;
        }

        /** Source of the validated principal's tenant; optional. */
        public Builder authenticatedTenantSupplier(AuthenticatedTenantSupplier supplier) {
            this.authenticatedTenantSupplier = supplier;
            return this;
        }

        /** Role lookup for the override check; null means nobody holds any role. */
        public Builder callerAuthorities(CallerAuthorities callerAuthorities) {
            this.callerAuthorities = callerAuthorities;
            return this;
        }

        /** Authority allowed to name a foreign tenant; blank means nobody. */
        public Builder tenantOverrideRole(String tenantOverrideRole) {
            this.tenantOverrideRole = tenantOverrideRole;
            return this;
        }

        public PipelineTriggerTenantPolicy build() {
            return new PipelineTriggerTenantPolicy(this);
        }
    }
}
