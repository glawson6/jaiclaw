package io.jaiclaw.pipeline.mcp

import io.jaiclaw.core.mcp.McpToolResult
import io.jaiclaw.core.tenant.DefaultTenantContext
import io.jaiclaw.core.tenant.TenantContext
import io.jaiclaw.core.tenant.TenantContextHolder
import io.jaiclaw.core.tenant.TenantGuard
import io.jaiclaw.core.tenant.TenantMode
import io.jaiclaw.core.tenant.TenantProperties
import io.jaiclaw.pipeline.ErrorStrategy
import io.jaiclaw.pipeline.PipelineContext
import io.jaiclaw.pipeline.PipelineDefinition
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
import spock.lang.Specification

import java.time.Duration

/**
 * SEV-063: the MCP {@code pipeline_status} and {@code pipeline_render} tools
 * read executions as the tenant on the {@link TenantContext} the MCP host
 * passes in. Another tenant's execution reads as "not found".
 */
class PipelineMcpExecutionTenancySpec extends Specification {

    PipelineExecutionTracker tracker = new PipelineExecutionTracker(10)
    PipelineRegistry registry = new PipelineRegistry()

    def setup() {
        registry.register(new PipelineDefinition("p", "p", null, [], true,
                new TriggerDefinition(TriggerType.MANUAL, null, null, null),
                ErrorStrategy.STOP, 3, null,
                [new StageDefinition("s1", StageType.PROCESSOR, "bean-s1",
                        null, null, null, null, null, null, null, null)],
                null, null))
        run("acme-1", "acme")
        run("globex-1", "globex")
        run("orphan", null)
    }

    def cleanup() {
        TenantContextHolder.clear()
    }

    private void run(String executionId, String tenantId) {
        PipelineContext ctx = new PipelineContext("p", executionId, tenantId, "corr",
                0, 1, null, null, Map.of(), Map.of())
        tracker.started(ctx)
        tracker.failed(ctx, "boom-" + executionId, Duration.ofMillis(5))
    }

    private PipelineMcpToolProvider provider(TenantMode mode) {
        ExecutionVisibility visibility =
                ExecutionVisibility.of(new TenantGuard(new TenantProperties(mode, "default", false)))
        PipelineRenderService renderService = new PipelineRenderService(
                registry, tracker, new PipelineAsciiRenderer(), new PipelineHtmlRenderer())
        renderService.setExecutionVisibility(visibility)
        PipelineMcpToolProvider p = new PipelineMcpToolProvider(
                Mock(PipelineGateway), registry, tracker, renderService)
        p.setExecutionVisibility(visibility)
        return p
    }

    private static TenantContext tenant(String id) {
        new DefaultTenantContext(id, id)
    }

    def "multi mode: pipeline_status returns the caller's own execution"() {
        when:
        McpToolResult r = provider(TenantMode.MULTI).execute("pipeline_status",
                [executionId: "acme-1"], tenant("acme"))

        then:
        !r.isError()
        r.content().contains('"executionId":"acme-1"')
    }

    def "multi mode: pipeline_status of #hiddenId reads exactly like an unknown id"() {
        given:
        PipelineMcpToolProvider p = provider(TenantMode.MULTI)

        when:
        McpToolResult hidden = p.execute("pipeline_status", [executionId: hiddenId], tenant("acme"))

        then:
        hidden.isError()
        hidden.content() == "Execution not found: " + hiddenId
        !hidden.content().contains("boom")

        where:
        hiddenId << ["globex-1", "orphan"]
    }

    def "multi mode: no TenantContext from the host sees no execution"() {
        expect:
        provider(TenantMode.MULTI).execute("pipeline_status", [executionId: "acme-1"], null).isError()
    }

    def "multi mode: the received TenantContext wins over a stale thread tenant"() {
        given:
        TenantContextHolder.set(tenant("globex"))

        when:
        McpToolResult r = provider(TenantMode.MULTI).execute("pipeline_status",
                [executionId: "globex-1"], tenant("acme"))

        then:
        r.isError()
    }

    def "multi mode: pipeline_render shows the caller's latest, and another tenant's id like a missing one"() {
        given:
        PipelineMcpToolProvider p = provider(TenantMode.MULTI)

        when:
        McpToolResult own = p.execute("pipeline_render", [pipelineId: "p", view: "table"], tenant("acme"))
        McpToolResult hidden = p.execute("pipeline_render",
                [pipelineId: "p", executionId: "globex-1", view: "table"], tenant("acme"))
        McpToolResult missing = p.execute("pipeline_render",
                [pipelineId: "p", executionId: "nope", view: "table"], tenant("acme"))
        McpToolResult stranger = p.execute("pipeline_render", [pipelineId: "p", view: "table"], tenant("initech"))

        then:
        own.content().contains("acme-1".substring(0, 6))
        !hidden.isError()
        hidden.content() == missing.content()
        stranger.content() == missing.content()
    }

    def "single mode: pipeline_status sees every tenant's execution"() {
        expect:
        !provider(TenantMode.SINGLE).execute("pipeline_status", [executionId: id], null).isError()

        where:
        id << ["acme-1", "globex-1", "orphan"]
    }
}
