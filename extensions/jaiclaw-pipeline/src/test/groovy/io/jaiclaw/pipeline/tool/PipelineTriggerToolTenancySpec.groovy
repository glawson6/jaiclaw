package io.jaiclaw.pipeline.tool

import io.jaiclaw.core.tenant.DefaultTenantContext
import io.jaiclaw.core.tenant.TenantContextHolder
import io.jaiclaw.core.tenant.TenantGuard
import io.jaiclaw.core.tenant.TenantMode
import io.jaiclaw.core.tenant.TenantProperties
import io.jaiclaw.core.tool.ToolCallback
import io.jaiclaw.core.tool.ToolResult
import io.jaiclaw.pipeline.PipelineContext
import io.jaiclaw.pipeline.PipelineRegistry
import io.jaiclaw.pipeline.gateway.PipelineExecutionHandle
import io.jaiclaw.pipeline.gateway.PipelineExecutionResult
import io.jaiclaw.pipeline.gateway.PipelineGateway
import io.jaiclaw.pipeline.render.PipelineRenderService
import io.jaiclaw.pipeline.tracking.PipelineExecutionTracker
import spock.lang.Specification

import java.time.Duration
import java.time.Instant

/**
 * SEV-002: {@code pipeline_trigger} runs as the agent session's tenant. The
 * model is not offered a {@code tenantId} argument and one it sends anyway is
 * ignored.
 */
class PipelineTriggerToolTenancySpec extends Specification {

    PipelineGateway gateway = Mock()
    PipelineExecutionHandle handle = new PipelineExecutionHandle("exec-1", "p1", Instant.now())

    def cleanup() {
        TenantContextHolder.clear()
    }

    private static TenantGuard guard(TenantMode mode) {
        new TenantGuard(new TenantProperties(mode, "default", false))
    }

    def "no pipeline agent tool advertises a tenantId argument"() {
        when:
        List<ToolCallback> tools = PipelineTools.all(
                gateway, Mock(PipelineRegistry), Mock(PipelineExecutionTracker),
                Mock(PipelineRenderService), guard(TenantMode.MULTI))

        then:
        tools.size() == 4
        tools.every { !it.definition().inputSchema().contains("tenantId") }
    }

    def "multi mode: a model-supplied tenantId is ignored and the session tenant is used"() {
        given:
        TenantContextHolder.set(new DefaultTenantContext("tenant-a", "tenant-a"))
        PipelineTriggerTool tool = new PipelineTriggerTool(gateway, guard(TenantMode.MULTI))

        when:
        ToolResult result = tool.execute([pipelineId: "p1", input: "hi", tenantId: "tenant-b"], null)

        then:
        1 * gateway.trigger("p1", "hi", "tenant-a") >> handle
        0 * gateway.trigger("p1", "hi", "tenant-b")
        result instanceof ToolResult.Success
    }

    def "multi mode: awaitSeconds path also uses the session tenant"() {
        given:
        TenantContextHolder.set(new DefaultTenantContext("tenant-a", "tenant-a"))
        PipelineTriggerTool tool = new PipelineTriggerTool(gateway, guard(TenantMode.MULTI))
        PipelineExecutionResult done = PipelineExecutionResult.success(
                new PipelineContext("p1", "exec-2", "tenant-a", null, 1, 1, null, null, [:], [:]),
                Instant.now(), Instant.now(), Duration.ofMillis(5))

        when:
        ToolResult result = tool.execute(
                [pipelineId: "p1", input: "hi", tenantId: "tenant-b", awaitSeconds: 3], null)

        then:
        1 * gateway.triggerAndAwait("p1", "hi", "tenant-a", null, Duration.ofSeconds(3)) >> done
        result instanceof ToolResult.Success
    }

    def "multi mode: no session tenant is a tool error, never a run as the model's tenant"() {
        given:
        PipelineTriggerTool tool = new PipelineTriggerTool(gateway, guard(TenantMode.MULTI))

        when:
        ToolResult result = tool.execute([pipelineId: "p1", tenantId: "tenant-b"], null)

        then:
        0 * gateway._
        result instanceof ToolResult.Error
    }

    def "single mode: a model-supplied tenantId is ignored and no tenant is sent"() {
        given:
        PipelineTriggerTool tool = new PipelineTriggerTool(gateway, guard(TenantMode.SINGLE))

        when:
        ToolResult result = tool.execute([pipelineId: "p1", input: "hi", tenantId: "tenant-b"], null)

        then:
        1 * gateway.trigger("p1", "hi") >> handle
        0 * gateway.trigger("p1", "hi", _)
        result instanceof ToolResult.Success
    }

    def "no TenantGuard wired: falls back to the thread's tenant context"() {
        given:
        TenantContextHolder.set(new DefaultTenantContext("tenant-a", "tenant-a"))
        PipelineTriggerTool tool = new PipelineTriggerTool(gateway)

        when:
        tool.execute([pipelineId: "p1", input: "hi", tenantId: "tenant-b"], null)

        then:
        1 * gateway.trigger("p1", "hi", "tenant-a") >> handle
    }
}
