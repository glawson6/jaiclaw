package io.jaiclaw.pipeline.web

import io.jaiclaw.core.tenant.DefaultTenantContext
import io.jaiclaw.core.tenant.TenantContextHolder
import io.jaiclaw.core.tenant.TenantGuard
import io.jaiclaw.core.tenant.TenantMode
import io.jaiclaw.core.tenant.TenantProperties
import io.jaiclaw.pipeline.ErrorStrategy
import io.jaiclaw.pipeline.PipelineContext
import io.jaiclaw.pipeline.PipelineDefinition
import io.jaiclaw.pipeline.PipelineProperties
import io.jaiclaw.pipeline.PipelineRegistry
import io.jaiclaw.pipeline.StageDefinition
import io.jaiclaw.pipeline.StageType
import io.jaiclaw.pipeline.TriggerDefinition
import io.jaiclaw.pipeline.TriggerType
import io.jaiclaw.pipeline.gateway.PipelineGateway
import io.jaiclaw.pipeline.render.PipelineAsciiRenderer
import io.jaiclaw.pipeline.render.PipelineHtmlRenderer
import io.jaiclaw.pipeline.render.PipelineRenderService
import io.jaiclaw.pipeline.tracking.ExecutionVisibility
import io.jaiclaw.pipeline.tracking.PipelineExecutionTracker
import io.jaiclaw.security.authn.JaiClawAuthentication
import io.jaiclaw.security.authn.SecurityContextAuthenticatedTenantSupplier
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.context.SecurityContextHolder
import spock.lang.Specification

import java.time.Duration

/**
 * SEV-063: the REST status endpoint ({@code GET /status/{executionId}}) and
 * the render endpoints ({@code GET /{id}/render}, {@code /{id}/render.html})
 * show only the caller's own tenant's executions in multi-tenant mode. A
 * hidden execution is indistinguishable from a missing one. Single-tenant
 * mode is unchanged.
 */
class PipelineExecutionTenancySpec extends Specification {

    PipelineExecutionTracker tracker = new PipelineExecutionTracker(10)
    PipelineRegistry registry = new PipelineRegistry()

    def setup() {
        registry.register(pipe("p"))
        run("acme-old", "acme", true)
        run("globex-1", "globex", false)
        run("acme-new", "acme", true)
        run("orphan", null, true)
        run("globex-newest", "globex", false)
    }

    def cleanup() {
        SecurityContextHolder.clearContext()
        TenantContextHolder.clear()
    }

    // ── fixtures ────────────────────────────────────────────────────

    private void run(String executionId, String tenantId, boolean success) {
        PipelineContext ctx = new PipelineContext("p", executionId, tenantId, "corr",
                0, 1, null, null, Map.of(), Map.of())
        tracker.started(ctx)
        if (success) {
            tracker.succeeded(ctx, Duration.ofMillis(5), "ok-" + executionId)
        } else {
            tracker.failed(ctx, "boom-" + executionId, Duration.ofMillis(5))
        }
    }

    private static PipelineDefinition pipe(String id) {
        new PipelineDefinition(id, id, null, [], true,
                new TriggerDefinition(TriggerType.MANUAL, null, null, null),
                ErrorStrategy.STOP, 3, null,
                [new StageDefinition("s1", StageType.PROCESSOR, "bean-s1",
                        null, null, null, null, null, null, null, null)],
                null, null)
    }

    private static ExecutionVisibility visibility(TenantMode mode) {
        ExecutionVisibility.of(new TenantGuard(new TenantProperties(mode, "default", false)),
                new SecurityContextAuthenticatedTenantSupplier())
    }

    private static void authenticate(String tenant) {
        SecurityContextHolder.getContext().setAuthentication(new JaiClawAuthentication(
                "key-" + tenant,
                tenant == null ? null : new DefaultTenantContext(tenant, tenant),
                null,
                JaiClawAuthentication.AuthSource.API_KEY,
                []))
    }

    private PipelineTriggerController statusController(TenantMode mode) {
        ObjectProvider<PipelineExecutionTracker> provider = Mock {
            getIfAvailable() >> tracker
        }
        PipelineTriggerController c = new PipelineTriggerController(
                Mock(PipelineGateway), Mock(PipelineProperties), provider)
        c.setExecutionVisibility(visibility(mode))
        return c
    }

    private PipelineRenderService renderService(TenantMode mode) {
        PipelineRenderService service = new PipelineRenderService(
                registry, tracker, new PipelineAsciiRenderer(), new PipelineHtmlRenderer())
        service.setExecutionVisibility(visibility(mode))
        return service
    }

    // ── status endpoint ─────────────────────────────────────────────

    def "multi mode: status of the caller's own execution is 200"() {
        given:
        authenticate("acme")

        when:
        ResponseEntity<?> response = statusController(TenantMode.MULTI).status("acme-new")

        then:
        response.statusCode == HttpStatus.OK
        (response.body as StatusBody).id() == "acme-new"
        (response.body as StatusBody).result() == "ok-acme-new"
    }

    def "multi mode: status of #hiddenId is the same 404 as an unknown id"() {
        given:
        authenticate("acme")
        PipelineTriggerController controller = statusController(TenantMode.MULTI)

        when:
        ResponseEntity<?> hidden = controller.status(hiddenId)
        ResponseEntity<?> missing = controller.status(hiddenId + "-x")

        then:
        hidden.statusCode == HttpStatus.NOT_FOUND
        hidden.body == new PipelineTriggerController.ErrorBody("No execution found for id: " + hiddenId)
        missing.statusCode == HttpStatus.NOT_FOUND
        missing.body.class == hidden.body.class
        !hidden.body.toString().contains("boom")

        where:
        hiddenId << ["globex-1", "orphan"]
    }

    def "multi mode: an unauthenticated caller with no tenant context sees no execution"() {
        expect:
        statusController(TenantMode.MULTI).status(id).statusCode == HttpStatus.NOT_FOUND

        where:
        id << ["acme-new", "globex-1", "orphan"]
    }

    def "multi mode: the thread's tenant context is used when no principal is present"() {
        given:
        TenantContextHolder.set(new DefaultTenantContext("globex", "globex"))
        PipelineTriggerController controller = statusController(TenantMode.MULTI)

        expect:
        controller.status("globex-1").statusCode == HttpStatus.OK
        controller.status("acme-new").statusCode == HttpStatus.NOT_FOUND
    }

    def "single mode: every execution's status is visible, tenant or not"() {
        expect:
        statusController(TenantMode.SINGLE).status(id).statusCode == HttpStatus.OK

        where:
        id << ["acme-new", "globex-1", "orphan"]
    }

    def "no visibility wired: the controller default is unrestricted (pre-1.5.0)"() {
        given:
        ObjectProvider<PipelineExecutionTracker> provider = Mock {
            getIfAvailable() >> tracker
        }
        PipelineTriggerController c = new PipelineTriggerController(
                Mock(PipelineGateway), Mock(PipelineProperties), provider)

        expect:
        c.status("globex-1").statusCode == HttpStatus.OK
    }

    // ── render service + endpoints ──────────────────────────────────

    def "multi mode: render picks the newest execution of the caller's own tenant"() {
        given:
        authenticate(tenant)
        PipelineRenderService service = renderService(TenantMode.MULTI)

        expect:
        service.viewModel("p", null).executionId() == expected
        service.mostRecentExecutionId("p") == Optional.ofNullable(expected)

        where:
        tenant    | expected
        "acme"    | "acme-new"
        "globex"  | "globex-newest"
        "initech" | null
    }

    def "multi mode: rendering another tenant's execution looks exactly like an unknown execution"() {
        given:
        authenticate("acme")
        PipelineRenderController controller = new PipelineRenderController(renderService(TenantMode.MULTI))

        when:
        ResponseEntity<?> hiddenAscii = controller.renderAscii("p", "table", hiddenId, "shell_120")
        ResponseEntity<?> missingAscii = controller.renderAscii("p", "table", "no-such-execution", "shell_120")
        ResponseEntity<?> hiddenHtml = controller.renderHtml("p", "table", hiddenId, "div")
        ResponseEntity<?> missingHtml = controller.renderHtml("p", "table", "no-such-execution", "div")

        then:
        hiddenAscii.statusCode == HttpStatus.OK
        hiddenAscii.body == missingAscii.body
        hiddenHtml.body == missingHtml.body
        !(hiddenAscii.body as String).contains("FAILED")
        !(hiddenHtml.body as String).contains(hiddenId)

        where:
        hiddenId << ["globex-1", "orphan"]
    }

    def "multi mode: rendering the caller's own execution by id works"() {
        given:
        authenticate("acme")

        expect:
        renderService(TenantMode.MULTI).viewModel("p", "acme-old").executionId() == "acme-old"
    }

    def "multi mode: no caller tenant renders the definition only"() {
        expect:
        renderService(TenantMode.MULTI).viewModel("p", null).executionId() == null
        renderService(TenantMode.MULTI).viewModel("p", "acme-new").executionId() == null
    }

    def "multi mode: an explicit scope overrides the thread's caller"() {
        given:
        authenticate("acme")
        PipelineRenderService service = renderService(TenantMode.MULTI)

        expect:
        service.viewModel("p", null, visibility(TenantMode.MULTI).forTenant("globex")).executionId() == "globex-newest"
    }

    def "single mode: render picks the newest execution of any tenant and renders any id"() {
        given:
        PipelineRenderService service = renderService(TenantMode.SINGLE)

        expect:
        service.viewModel("p", null).executionId() == "globex-newest"
        service.viewModel("p", "orphan").executionId() == "orphan"
        service.viewModel("p", "globex-1").executionId() == "globex-1"
    }
}
