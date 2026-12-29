package io.jaiclaw.pipeline.tool

import io.jaiclaw.core.tenant.DefaultTenantContext
import io.jaiclaw.core.tenant.TenantContextHolder
import io.jaiclaw.core.tenant.TenantGuard
import io.jaiclaw.core.tenant.TenantMode
import io.jaiclaw.core.tenant.TenantProperties
import io.jaiclaw.core.tool.ToolCallback
import io.jaiclaw.core.tool.ToolResult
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
 * SEV-063: the agent tools {@code pipeline_status} and {@code pipeline_render}
 * see only the agent session's tenant's executions in multi-tenant mode.
 */
class PipelineToolsExecutionTenancySpec extends Specification {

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
        tracker.succeeded(ctx, Duration.ofMillis(5))
    }

    private static TenantGuard guard(TenantMode mode) {
        new TenantGuard(new TenantProperties(mode, "default", false))
    }

    private Map<String, ToolCallback> tools(TenantMode mode) {
        PipelineRenderService renderService = new PipelineRenderService(
                registry, tracker, new PipelineAsciiRenderer(), new PipelineHtmlRenderer())
        renderService.setExecutionVisibility(ExecutionVisibility.of(guard(mode)))
        List<ToolCallback> all = PipelineTools.all(
                Mock(PipelineGateway), registry, tracker, renderService, guard(mode))
        return all.collectEntries { [(it.definition().name()): it] }
    }

    private static String errorOf(ToolResult result) {
        (result as ToolResult.Error).message()
    }

    def "multi mode: pipeline_status returns the session tenant's own execution"() {
        given:
        TenantContextHolder.set(new DefaultTenantContext("acme", "acme"))

        when:
        ToolResult result = tools(TenantMode.MULTI)["pipeline_status"].execute([executionId: "acme-1"], null)

        then:
        result instanceof ToolResult.Success
    }

    def "multi mode: pipeline_status of #hiddenId is the same error as an unknown id"() {
        given:
        TenantContextHolder.set(new DefaultTenantContext("acme", "acme"))
        ToolCallback status = tools(TenantMode.MULTI)["pipeline_status"]

        when:
        ToolResult hidden = status.execute([executionId: hiddenId], null)
        ToolResult missing = status.execute([executionId: "zz"], null)

        then:
        hidden instanceof ToolResult.Error
        errorOf(hidden) == errorOf(missing).replace("zz", hiddenId)

        where:
        hiddenId << ["globex-1", "orphan"]
    }

    def "multi mode: a session with no tenant sees no execution"() {
        expect:
        tools(TenantMode.MULTI)["pipeline_status"].execute([executionId: "acme-1"], null) instanceof ToolResult.Error
    }

    def "multi mode: pipeline_render shows only the session tenant's executions"() {
        given:
        TenantContextHolder.set(new DefaultTenantContext("acme", "acme"))
        ToolCallback render = tools(TenantMode.MULTI)["pipeline_render"]

        when:
        String own = (render.execute([pipelineId: "p", view: "table"], null) as ToolResult.Success).content()
        String hidden = (render.execute([pipelineId: "p", executionId: "globex-1", view: "table"], null) as ToolResult.Success).content()
        String missing = (render.execute([pipelineId: "p", executionId: "nope", view: "table"], null) as ToolResult.Success).content()

        then: "the latest visible run is acme-1, although globex-1 and orphan are newer"
        own.contains("acme-1")
        hidden == missing
    }

    def "single mode: pipeline_status sees every tenant's execution"() {
        expect:
        tools(TenantMode.SINGLE)["pipeline_status"].execute([executionId: id], null) instanceof ToolResult.Success

        where:
        id << ["acme-1", "globex-1", "orphan"]
    }

    def "single mode: pipeline_render picks the newest execution of any tenant"() {
        when:
        String out = (tools(TenantMode.SINGLE)["pipeline_render"].execute([pipelineId: "p", view: "table"], null) as ToolResult.Success).content()

        then:
        out.contains("orphan")
    }
}
