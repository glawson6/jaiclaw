package io.jaiclaw.pipeline.web

import io.jaiclaw.core.hook.event.HookEvent
import io.jaiclaw.core.hook.event.PipelineExecutionStartedEvent
import io.jaiclaw.core.hook.event.PipelineStageCompletedEvent
import io.jaiclaw.core.tenant.AuthenticatedTenantSupplier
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
import io.jaiclaw.pipeline.tracking.ExecutionVisibility
import io.jaiclaw.pipeline.tracking.PipelineExecutionSummary
import io.jaiclaw.pipeline.tracking.PipelineExecutionTracker
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import spock.lang.Specification

import java.time.Duration

/**
 * SEV-063: SSE subscribers see only their own tenant's executions — both the
 * initial {@code snapshot}'s {@code recentExecutions} and every live event,
 * on the per-pipeline and the whole-system stream. The tenant is captured at
 * subscribe time; the event is published on whatever thread ran the stage.
 */
class PipelineEventBroadcasterTenancySpec extends Specification {

    PipelineRegistry registry = new PipelineRegistry()
    PipelineExecutionTracker tracker = new PipelineExecutionTracker(10)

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

    private PipelineEventBroadcaster broadcaster(TenantMode mode, boolean snapshot = false) {
        TenantGuard guard = new TenantGuard(new TenantProperties(mode, "default", false))
        new PipelineEventBroadcaster(registry, tracker, guard,
                new PipelineProperties.SseProperties(true, 15, 100, 300, snapshot))
    }

    /** A recording emitter: every send's data objects, in order. */
    private SseEmitter recording(List<Object> sink) {
        SseEmitter emitter = Spy(new SseEmitter(60_000L))
        emitter.send(_ as SseEmitter.SseEventBuilder) >> { args ->
            (args[0] as SseEmitter.SseEventBuilder).build().each { sink << it.data }
        }
        return emitter
    }

    /** Registers {@code emitter} as {@code tenant} (null = no tenant context). */
    private static void subscribe(PipelineEventBroadcaster b, String tenant, String pipelineId, SseEmitter emitter) {
        if (tenant != null) {
            TenantContextHolder.set(new DefaultTenantContext(tenant, tenant))
        }
        try {
            b.register(pipelineId, emitter)
        } finally {
            TenantContextHolder.clear()
        }
    }

    private static List<HookEvent> events(List<Object> sink) {
        sink.findAll { it instanceof HookEvent } as List<HookEvent>
    }

    private static Map snapshot(List<Object> sink) {
        sink.find { it instanceof Map } as Map
    }

    private static void publishMixed(PipelineEventBroadcaster b) {
        b.onExecutionStarted(PipelineExecutionStartedEvent.of("p", "acme-2", "acme"))
        b.onExecutionStarted(PipelineExecutionStartedEvent.of("p", "globex-2", "globex"))
        b.onExecutionStarted(PipelineExecutionStartedEvent.of("p", "orphan-2", null))
        b.onStageCompleted(PipelineStageCompletedEvent.of("p", "globex-2", "globex", "s1", "PROCESSOR", 0, "secret", 5L))
    }

    // ── snapshot ───────────────────────────────────────────────────

    def "multi mode: the snapshot lists only the subscriber's own tenant's executions"() {
        given:
        PipelineEventBroadcaster b = broadcaster(TenantMode.MULTI, true)
        List<Object> acme = []
        List<Object> nobody = []

        when:
        subscribe(b, "acme", "p", recording(acme))
        subscribe(b, null, "p", recording(nobody))

        then:
        (snapshot(acme).recentExecutions as List<PipelineExecutionSummary>)*.executionId() == ["acme-1"]
        (snapshot(nobody).recentExecutions as List).isEmpty()
        snapshot(nobody).definition != null
    }

    def "single mode: the snapshot lists every execution"() {
        given:
        PipelineEventBroadcaster b = broadcaster(TenantMode.SINGLE, true)
        List<Object> sink = []

        when:
        subscribe(b, null, "p", recording(sink))

        then:
        (snapshot(sink).recentExecutions as List<PipelineExecutionSummary>)*.executionId() ==
                ["acme-1", "globex-1", "orphan"]
    }

    // ── live events ────────────────────────────────────────────────

    def "multi mode: a #stream subscriber receives only its own tenant's live events"() {
        given:
        PipelineEventBroadcaster b = broadcaster(TenantMode.MULTI)
        List<Object> acme = []
        List<Object> globex = []
        subscribe(b, "acme", stream, recording(acme))
        subscribe(b, "globex", stream, recording(globex))

        when: "published on a thread carrying some other tenant's context"
        TenantContextHolder.set(new DefaultTenantContext("acme", "acme"))
        publishMixed(b)
        TenantContextHolder.clear()

        then:
        events(acme)*.tenantId() == ["acme"]
        events(globex)*.tenantId() == ["globex", "globex"]

        where:
        stream << ["p", PipelineEventBroadcaster.GLOBAL_PIPELINE_ID]
    }

    def "multi mode: an event with no tenant reaches nobody and publishing it never throws"() {
        given:
        PipelineEventBroadcaster b = broadcaster(TenantMode.MULTI)
        List<Object> acme = []
        subscribe(b, "acme", PipelineEventBroadcaster.GLOBAL_PIPELINE_ID, recording(acme))

        when: "no tenant context on the publishing thread either"
        b.onExecutionStarted(PipelineExecutionStartedEvent.of("p", "orphan-2", null))

        then:
        noExceptionThrown()
        events(acme).isEmpty()
    }

    def "multi mode: a subscriber with no tenant receives no events"() {
        given:
        PipelineEventBroadcaster b = broadcaster(TenantMode.MULTI)
        List<Object> nobody = []
        subscribe(b, null, PipelineEventBroadcaster.GLOBAL_PIPELINE_ID, recording(nobody))

        when:
        publishMixed(b)

        then:
        events(nobody).isEmpty()
    }

    def "multi mode: the authenticated principal decides the subscriber's tenant"() {
        given:
        PipelineEventBroadcaster b = broadcaster(TenantMode.MULTI)
        AuthenticatedTenantSupplier supplier =
                { -> Optional.of(new DefaultTenantContext("globex", "globex")) } as AuthenticatedTenantSupplier
        b.setExecutionVisibility(ExecutionVisibility.of(
                new TenantGuard(new TenantProperties(TenantMode.MULTI, "default", false)), supplier))
        List<Object> sink = []
        subscribe(b, "acme", "p", recording(sink))   // thread says acme, principal says globex

        when:
        publishMixed(b)

        then:
        events(sink)*.tenantId() == ["globex", "globex"]
    }

    def "multi mode: the per-tenant connection cap still applies per tenant"() {
        given:
        TenantGuard guard = new TenantGuard(new TenantProperties(TenantMode.MULTI, "default", false))
        PipelineEventBroadcaster b = new PipelineEventBroadcaster(registry, tracker, guard,
                new PipelineProperties.SseProperties(true, 15, 1, 300, false))

        when:
        TenantContextHolder.set(new DefaultTenantContext("acme", "acme"))
        SseEmitter first = b.register("p", new SseEmitter(60_000L))
        SseEmitter second = b.register("p", new SseEmitter(60_000L))
        TenantContextHolder.set(new DefaultTenantContext("globex", "globex"))
        SseEmitter third = b.register("p", new SseEmitter(60_000L))

        then:
        first != null
        second == null
        third != null
    }

    def "single mode: every subscriber receives every event"() {
        given:
        PipelineEventBroadcaster b = broadcaster(TenantMode.SINGLE)
        List<Object> sink = []
        subscribe(b, null, "p", recording(sink))

        when:
        publishMixed(b)

        then:
        events(sink).size() == 4
    }
}
