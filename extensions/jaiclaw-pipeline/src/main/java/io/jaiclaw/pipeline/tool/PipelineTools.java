package io.jaiclaw.pipeline.tool;

import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.core.tool.ToolCallback;
import io.jaiclaw.pipeline.PipelineRegistry;
import io.jaiclaw.pipeline.gateway.PipelineGateway;
import io.jaiclaw.pipeline.render.PipelineRenderService;
import io.jaiclaw.pipeline.tracking.PipelineExecutionTracker;
import io.jaiclaw.tools.ToolRegistry;

import java.util.List;

/**
 * Factory + registrar for the pipeline agent tools. Consumed by
 * {@code PipelineAutoConfiguration}'s {@code PipelineToolsRegistrar} bean.
 *
 * <p>Follows the {@code KanbanTools} pattern
 * ({@code extensions/jaiclaw-kanban/src/main/java/io/jaiclaw/kanban/tool/KanbanTools.java})
 * — {@link #all(PipelineGateway, PipelineRegistry, PipelineExecutionTracker, PipelineRenderService)}
 * returns the tool instances (used by specs), while
 * {@link #registerAll(ToolRegistry, PipelineGateway, PipelineRegistry, PipelineExecutionTracker, PipelineRenderService)}
 * pushes them into the runtime's tool registry.
 *
 * <p>{@code renderService} may be {@code null} — in that case
 * {@code pipeline_render} is omitted from the returned list (the
 * renderer is optional, wired only when the render subsystem is on the
 * classpath).
 *
 * <p>{@code tenantGuard} may be {@code null}; {@code pipeline_trigger} then reads
 * the session tenant from the thread's tenant context. It never takes a tenant
 * from the model (SEV-002). {@code pipeline_status} uses the same guard to
 * show only the session tenant's executions in multi-tenant mode (SEV-063);
 * {@code pipeline_render} gets the same filter from the render service.
 */
public final class PipelineTools {

    private PipelineTools() {}

    public static List<ToolCallback> all(
            PipelineGateway gateway,
            PipelineRegistry registry,
            PipelineExecutionTracker tracker,
            PipelineRenderService renderService) {
        return all(gateway, registry, tracker, renderService, null);
    }

    public static List<ToolCallback> all(
            PipelineGateway gateway,
            PipelineRegistry registry,
            PipelineExecutionTracker tracker,
            PipelineRenderService renderService,
            TenantGuard tenantGuard) {
        if (renderService == null) {
            return List.of(
                    new PipelineListTool(registry),
                    new PipelineTriggerTool(gateway, tenantGuard),
                    new PipelineStatusTool(tracker, tenantGuard)
            );
        }
        return List.of(
                new PipelineListTool(registry),
                new PipelineTriggerTool(gateway, tenantGuard),
                new PipelineStatusTool(tracker, tenantGuard),
                new PipelineRenderTool(renderService)
        );
    }

    public static void registerAll(
            ToolRegistry toolRegistry,
            PipelineGateway gateway,
            PipelineRegistry registry,
            PipelineExecutionTracker tracker,
            PipelineRenderService renderService) {
        registerAll(toolRegistry, gateway, registry, tracker, renderService, null);
    }

    public static void registerAll(
            ToolRegistry toolRegistry,
            PipelineGateway gateway,
            PipelineRegistry registry,
            PipelineExecutionTracker tracker,
            PipelineRenderService renderService,
            TenantGuard tenantGuard) {
        all(gateway, registry, tracker, renderService, tenantGuard).forEach(toolRegistry::register);
    }
}
