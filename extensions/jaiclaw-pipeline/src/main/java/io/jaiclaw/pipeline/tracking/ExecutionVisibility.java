package io.jaiclaw.pipeline.tracking;

import io.jaiclaw.core.tenant.AuthenticatedTenantSupplier;
import io.jaiclaw.core.tenant.TenantContext;
import io.jaiclaw.core.tenant.TenantGuard;

import java.util.List;
import java.util.Optional;

/**
 * The one place that decides which tracked pipeline executions a caller may
 * see (SEV-063, 1.5.0).
 *
 * <p>{@link PipelineExecutionTracker} keeps every tenant's executions in one
 * store. Every caller-facing surface that reads it — the REST status and
 * render endpoints, the SSE snapshot and live events, the agent tools and the
 * MCP tools — asks this class for a {@link Scope} and reads through it.
 *
 * <p>The rule:
 * <ul>
 *   <li><b>SINGLE mode</b> (or no {@link TenantGuard} wired): every execution
 *       is visible. Nothing changes from earlier releases.</li>
 *   <li><b>MULTI mode</b>: an execution is visible only when its
 *       {@code tenantId} equals the caller's tenant. An execution recorded
 *       with no tenant is visible to nobody, and a caller with no tenant sees
 *       nothing.</li>
 * </ul>
 *
 * <p>A hidden execution must look exactly like a missing one — surfaces map
 * an empty {@link Scope#byId} to the same not-found response they use for an
 * unknown id, never to "forbidden", so execution ids cannot be probed.
 *
 * <p>The caller's tenant is either given explicitly ({@link #forTenant}, used
 * by the MCP provider with the {@link TenantContext} it receives) or resolved
 * from the current thread ({@link #forCurrentCaller}): the validated
 * principal from {@link AuthenticatedTenantSupplier} first, then the
 * {@link TenantGuard} thread context.
 */
public final class ExecutionVisibility {

    private static final ExecutionVisibility UNRESTRICTED = new ExecutionVisibility(null, null);

    private final TenantGuard tenantGuard;
    private final AuthenticatedTenantSupplier authenticatedTenantSupplier;

    private ExecutionVisibility(TenantGuard tenantGuard, AuthenticatedTenantSupplier authenticatedTenantSupplier) {
        this.tenantGuard = tenantGuard;
        this.authenticatedTenantSupplier = authenticatedTenantSupplier;
    }

    /** Everything visible to everyone — the SINGLE-mode behaviour. */
    public static ExecutionVisibility unrestricted() {
        return UNRESTRICTED;
    }

    /**
     * Visibility driven by the tenant mode of {@code tenantGuard}; the caller's
     * tenant comes from the guard's thread context. Null means SINGLE mode.
     */
    public static ExecutionVisibility of(TenantGuard tenantGuard) {
        return of(tenantGuard, null);
    }

    /**
     * As {@link #of(TenantGuard)}, but the authenticated principal's tenant
     * (when present) takes precedence over the thread context.
     */
    public static ExecutionVisibility of(TenantGuard tenantGuard, AuthenticatedTenantSupplier supplier) {
        if (tenantGuard == null) {
            return UNRESTRICTED;
        }
        return new ExecutionVisibility(tenantGuard, supplier);
    }

    /** Whether the tenant filter is active (MULTI mode). */
    public boolean isMultiTenant() {
        return tenantGuard != null && tenantGuard.isMultiTenant();
    }

    /** Scope for an explicitly known caller tenant (null or blank means "no tenant"). */
    public Scope forTenant(String callerTenantId) {
        if (!isMultiTenant()) {
            return Scope.ALL;
        }
        return Scope.ofTenant(callerTenantId);
    }

    /**
     * Scope for whoever is calling on this thread: the validated principal's
     * tenant, falling back to the {@link TenantGuard} thread context.
     */
    public Scope forCurrentCaller() {
        if (!isMultiTenant()) {
            return Scope.ALL;
        }
        return Scope.ofTenant(currentCallerTenant());
    }

    private String currentCallerTenant() {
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

    /**
     * What one caller may see. Obtain from {@link #forTenant} or
     * {@link #forCurrentCaller}; read the tracker through it.
     */
    public static final class Scope {

        /** Sees every execution (SINGLE mode). */
        public static final Scope ALL = new Scope(true, null);

        /** Sees nothing (MULTI mode, caller has no tenant). */
        public static final Scope NONE = new Scope(false, null);

        private final boolean unrestricted;
        private final String tenantId;

        private Scope(boolean unrestricted, String tenantId) {
            this.unrestricted = unrestricted;
            this.tenantId = tenantId;
        }

        static Scope ofTenant(String tenantId) {
            if (tenantId == null || tenantId.isBlank()) {
                return NONE;
            }
            return new Scope(false, tenantId);
        }

        /** Whether this scope sees everything. */
        public boolean isUnrestricted() {
            return unrestricted;
        }

        /** The caller's tenant; null for {@link #ALL} and {@link #NONE}. */
        public String tenantId() {
            return tenantId;
        }

        /** Whether data belonging to {@code ownerTenantId} (nullable) is visible. */
        public boolean canSeeTenant(String ownerTenantId) {
            if (unrestricted) {
                return true;
            }
            return tenantId != null && tenantId.equals(ownerTenantId);
        }

        /** Whether the execution is visible. A null summary is not. */
        public boolean canSee(PipelineExecutionSummary summary) {
            return summary != null && canSeeTenant(summary.tenantId());
        }

        /** The execution, or empty when it is missing <em>or</em> not visible. */
        public Optional<PipelineExecutionSummary> byId(PipelineExecutionTracker tracker, String executionId) {
            if (tracker == null) {
                return Optional.empty();
            }
            Optional<PipelineExecutionSummary> found = tracker.byId(executionId);
            return found == null ? Optional.empty() : found.filter(this::canSee);
        }

        /** The pipeline's visible executions, oldest first (the tracker's order). */
        public List<PipelineExecutionSummary> recent(PipelineExecutionTracker tracker, String pipelineId) {
            if (tracker == null) {
                return List.of();
            }
            List<PipelineExecutionSummary> all = tracker.recent(pipelineId);
            if (all == null || all.isEmpty()) {
                return List.of();
            }
            if (unrestricted) {
                return all;
            }
            return all.stream().filter(this::canSee).toList();
        }

        /** The newest visible execution of the pipeline, if any. */
        public Optional<PipelineExecutionSummary> latest(PipelineExecutionTracker tracker, String pipelineId) {
            List<PipelineExecutionSummary> visible = recent(tracker, pipelineId);
            if (visible.isEmpty()) {
                return Optional.empty();
            }
            return Optional.ofNullable(visible.get(visible.size() - 1));
        }

        @Override
        public String toString() {
            if (unrestricted) return "Scope[ALL]";
            return tenantId == null ? "Scope[NONE]" : "Scope[tenant=" + tenantId + "]";
        }
    }
}
