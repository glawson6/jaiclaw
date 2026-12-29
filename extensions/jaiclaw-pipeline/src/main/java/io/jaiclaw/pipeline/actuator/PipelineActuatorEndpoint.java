package io.jaiclaw.pipeline.actuator;

import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.pipeline.PipelineDefinition;
import io.jaiclaw.pipeline.PipelineRegistry;
import io.jaiclaw.pipeline.tracking.ExecutionVisibility;
import io.jaiclaw.pipeline.tracking.PipelineExecutionSummary;
import io.jaiclaw.pipeline.tracking.PipelineExecutionTracker;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.Selector;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Spring Boot Actuator endpoint exposing pipeline metadata and recent executions
 * under {@code /actuator/pipelines}.
 *
 * <p>This is an operator endpoint: it returns the full execution record
 * (tenant id, failure reason, stage timings) and must sit behind admin auth,
 * like every other {@code /actuator/**} path. In multi-tenant mode its
 * execution data is still filtered to the caller's tenant (SEV-010) through
 * the same {@link ExecutionVisibility} rule as the caller-facing surfaces, so
 * an operator sees only the tenant their request resolves to; pipeline
 * definitions ({@code GET /actuator/pipelines}) are listed for every tenant.
 * Single-tenant mode shows everything.
 */
@Endpoint(id = "pipelines")
public class PipelineActuatorEndpoint {

    private final PipelineRegistry registry;
    private final PipelineExecutionTracker tracker;
    /**
     * Multi-tenant filter (SEV-010, SEV-063). Built from the optional
     * {@link TenantGuard}; unrestricted when none is wired or in SINGLE mode.
     */
    private ExecutionVisibility executionVisibility;

    public PipelineActuatorEndpoint(PipelineRegistry registry, PipelineExecutionTracker tracker) {
        this(registry, tracker, null);
    }

    public PipelineActuatorEndpoint(PipelineRegistry registry, PipelineExecutionTracker tracker,
                                    @Nullable TenantGuard tenantGuard) {
        this.registry = registry;
        this.tracker = tracker;
        this.executionVisibility = ExecutionVisibility.of(tenantGuard);
    }

    /**
     * Replaces the visibility derived from the constructor's {@link TenantGuard}
     * with a shared one (which also honours the authenticated principal's
     * tenant). Null keeps the current one.
     */
    public void setExecutionVisibility(@Nullable ExecutionVisibility executionVisibility) {
        if (executionVisibility != null) {
            this.executionVisibility = executionVisibility;
        }
    }

    /** {@code GET /actuator/pipelines} — list all registered pipelines. */
    @ReadOperation
    public Map<String, Object> list() {
        List<Map<String, Object>> pipelines = registry.getAll().stream()
                .map(PipelineActuatorEndpoint::summarize)
                .toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("count", pipelines.size());
        result.put("pipelines", pipelines);
        return result;
    }

    /** {@code GET /actuator/pipelines/{id}} — definition + recent executions. */
    @ReadOperation
    public Map<String, Object> byId(@Selector String id) {
        PipelineDefinition definition = registry.get(id);
        if (definition == null) {
            return Map.of("error", "Pipeline '" + id + "' not found");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("definition", summarize(definition));
        if (tracker != null) {
            result.put("recentExecutions", executionVisibility.forCurrentCaller().recent(tracker, id).stream()
                    .map(PipelineActuatorEndpoint::summarize)
                    .toList());
        } else {
            result.put("recentExecutions", List.of());
        }
        return result;
    }

    /** {@code GET /actuator/pipelines/{id}/{executionId}} — full execution detail. */
    @ReadOperation
    public Map<String, Object> executionById(@Selector String id, @Selector String executionId) {
        if (tracker == null) {
            return Map.of("error", "Execution tracker is disabled");
        }
        Optional<PipelineExecutionSummary> summary =
                executionVisibility.forCurrentCaller().byId(tracker, executionId);
        if (summary.isEmpty() || !id.equals(summary.get().pipelineId())) {
            // SEV-010: in multi-tenant mode, treat cross-tenant lookups
            // exactly like not-found so we don't leak the existence of
            // another tenant's execution, let alone its failure reason.
            return Map.of("error", "Execution '" + executionId + "' not found for pipeline '" + id + "'");
        }
        return summarize(summary.get());
    }

    private static Map<String, Object> summarize(PipelineDefinition definition) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", definition.id());
        map.put("name", definition.name());
        map.put("enabled", definition.enabled());
        map.put("trigger", definition.trigger() != null ? definition.trigger().type().name() : null);
        map.put("errorStrategy", definition.errorStrategy().name());
        map.put("stageCount", definition.stages().size());
        map.put("stageNames", definition.stages().stream().map(s -> s.name()).toList());
        return map;
    }

    private static Map<String, Object> summarize(PipelineExecutionSummary summary) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("executionId", summary.executionId());
        map.put("pipelineId", summary.pipelineId());
        map.put("tenantId", summary.tenantId());
        map.put("status", summary.status().name());
        map.put("startedAt", summary.startedAt());
        map.put("completedAt", summary.completedAt());
        map.put("currentStage", summary.currentStage());
        map.put("totalDurationMs", summary.totalDuration() != null ? summary.totalDuration().toMillis() : null);
        Map<String, Long> stageDurations = new LinkedHashMap<>();
        summary.stageDurations().forEach((name, dur) -> stageDurations.put(name, dur.toMillis()));
        map.put("stageDurationsMs", stageDurations);
        map.put("failureReason", summary.failureReason());
        return map;
    }
}
