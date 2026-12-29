package io.jaiclaw.pipeline.tracking

import io.jaiclaw.core.tenant.AuthenticatedTenantSupplier
import io.jaiclaw.core.tenant.DefaultTenantContext
import io.jaiclaw.core.tenant.TenantContextHolder
import io.jaiclaw.core.tenant.TenantGuard
import io.jaiclaw.core.tenant.TenantMode
import io.jaiclaw.core.tenant.TenantProperties
import io.jaiclaw.pipeline.PipelineContext
import spock.lang.Specification

/**
 * SEV-063: the one visibility rule every caller-facing surface reads the
 * execution tracker through.
 */
class ExecutionVisibilitySpec extends Specification {

    PipelineExecutionTracker tracker = new PipelineExecutionTracker(10)

    def setup() {
        start("a-1", "p", "acme")
        start("g-1", "p", "globex")
        start("n-1", "p", null)
        start("a-2", "p", "acme")
        start("g-2", "p", "globex")
    }

    def cleanup() {
        TenantContextHolder.clear()
    }

    private void start(String executionId, String pipelineId, String tenantId) {
        tracker.started(new PipelineContext(pipelineId, executionId, tenantId, "corr",
                0, 1, null, null, Map.of(), Map.of()))
    }

    private static TenantGuard guard(TenantMode mode) {
        new TenantGuard(new TenantProperties(mode, "default", false))
    }

    def "single mode: every execution is visible, including tenant-less ones"() {
        given:
        ExecutionVisibility.Scope scope = ExecutionVisibility.of(guard(TenantMode.SINGLE)).forCurrentCaller()

        expect:
        scope.isUnrestricted()
        scope.byId(tracker, "g-1").isPresent()
        scope.byId(tracker, "n-1").isPresent()
        scope.recent(tracker, "p")*.executionId() == ["a-1", "g-1", "n-1", "a-2", "g-2"]
        scope.latest(tracker, "p").get().executionId() == "g-2"
    }

    def "no TenantGuard means unrestricted"() {
        expect:
        ExecutionVisibility.of(null).forTenant("whoever") == ExecutionVisibility.Scope.ALL
        ExecutionVisibility.unrestricted().forCurrentCaller() == ExecutionVisibility.Scope.ALL
        !ExecutionVisibility.of(null).isMultiTenant()
    }

    def "multi mode: own tenant visible, other tenant and null tenant look missing"() {
        given:
        ExecutionVisibility.Scope scope = ExecutionVisibility.of(guard(TenantMode.MULTI)).forTenant("acme")

        expect:
        scope.byId(tracker, "a-1").isPresent()
        scope.byId(tracker, "g-1") == Optional.empty()
        scope.byId(tracker, "n-1") == Optional.empty()
        scope.byId(tracker, "never-existed") == Optional.empty()
        scope.recent(tracker, "p")*.executionId() == ["a-1", "a-2"]
    }

    def "multi mode: latest skips newer executions of other tenants"() {
        given:
        ExecutionVisibility visibility = ExecutionVisibility.of(guard(TenantMode.MULTI))

        expect:
        visibility.forTenant("acme").latest(tracker, "p").get().executionId() == "a-2"
        visibility.forTenant("globex").latest(tracker, "p").get().executionId() == "g-2"
        visibility.forTenant("initech").latest(tracker, "p").isEmpty()
    }

    def "multi mode: a caller with no tenant sees nothing"() {
        given:
        ExecutionVisibility visibility = ExecutionVisibility.of(guard(TenantMode.MULTI))

        expect:
        visibility.forTenant(callerTenant) == ExecutionVisibility.Scope.NONE
        visibility.forCurrentCaller() == ExecutionVisibility.Scope.NONE
        visibility.forTenant(callerTenant).recent(tracker, "p").isEmpty()
        visibility.forTenant(callerTenant).byId(tracker, "n-1").isEmpty()
        !visibility.forTenant(callerTenant).canSeeTenant(null)

        where:
        callerTenant << [null, "", "  "]
    }

    def "multi mode: forCurrentCaller reads the thread's tenant context"() {
        given:
        TenantContextHolder.set(new DefaultTenantContext("globex", "globex"))

        when:
        ExecutionVisibility.Scope scope = ExecutionVisibility.of(guard(TenantMode.MULTI)).forCurrentCaller()

        then:
        scope.tenantId() == "globex"
        scope.recent(tracker, "p")*.executionId() == ["g-1", "g-2"]
    }

    def "multi mode: the authenticated principal's tenant wins over the thread context"() {
        given:
        TenantContextHolder.set(new DefaultTenantContext("globex", "globex"))
        AuthenticatedTenantSupplier supplier =
                { -> Optional.of(new DefaultTenantContext("acme", "acme")) } as AuthenticatedTenantSupplier

        when:
        ExecutionVisibility.Scope scope = ExecutionVisibility.of(guard(TenantMode.MULTI), supplier).forCurrentCaller()

        then:
        scope.tenantId() == "acme"
    }

    def "multi mode: an empty principal falls back to the thread context"() {
        given:
        TenantContextHolder.set(new DefaultTenantContext("globex", "globex"))
        AuthenticatedTenantSupplier supplier = { -> Optional.empty() } as AuthenticatedTenantSupplier

        expect:
        ExecutionVisibility.of(guard(TenantMode.MULTI), supplier).forCurrentCaller().tenantId() == "globex"
    }

    def "null tracker reads as empty"() {
        given:
        ExecutionVisibility.Scope scope = ExecutionVisibility.Scope.ALL

        expect:
        scope.byId(null, "a-1").isEmpty()
        scope.recent(null, "p").isEmpty()
        scope.latest(null, "p").isEmpty()
    }
}
