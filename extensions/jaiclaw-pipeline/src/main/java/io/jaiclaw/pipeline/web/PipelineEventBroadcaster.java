package io.jaiclaw.pipeline.web;

import io.jaiclaw.core.hook.event.HookEvent;
import io.jaiclaw.core.hook.event.PipelineExecutionCompletedEvent;
import io.jaiclaw.core.hook.event.PipelineExecutionFailedEvent;
import io.jaiclaw.core.hook.event.PipelineExecutionStartedEvent;
import io.jaiclaw.core.hook.event.PipelineStageCompletedEvent;
import io.jaiclaw.core.hook.event.PipelineStageFailedEvent;
import io.jaiclaw.core.hook.event.PipelineStageStartedEvent;
import io.jaiclaw.core.tenant.TenantContextHolder;
import io.jaiclaw.core.tenant.TenantContextPropagator;
import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.pipeline.PipelineProperties;
import io.jaiclaw.pipeline.PipelineDefinition;
import io.jaiclaw.pipeline.PipelineRegistry;
import io.jaiclaw.pipeline.tracking.ExecutionVisibility;
import io.jaiclaw.pipeline.tracking.PipelineExecutionSummary;
import io.jaiclaw.pipeline.tracking.PipelineExecutionTracker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.EventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Holds {@link SseEmitter}s grouped by {@code pipelineId} and fans out
 * typed pipeline lifecycle events to each. A sentinel pipeline id
 * {@link #GLOBAL_PIPELINE_ID} provides a whole-system stream — an emitter
 * registered under {@code GLOBAL} sees every event it may see regardless
 * of pipeline id.
 *
 * <p><b>Tenancy (SEV-063, 2.0.0).</b> Each subscription captures the
 * subscriber's {@link ExecutionVisibility.Scope} when it connects (the
 * authenticated principal's tenant, falling back to the thread's tenant
 * context). Every live event and the initial snapshot's
 * {@code recentExecutions} pass through that scope: in multi-tenant mode a
 * subscriber receives only its own tenant's events, an event carrying no
 * tenant reaches nobody, and a subscriber with no tenant receives no
 * execution data at all. Single-tenant mode delivers every event to every
 * subscriber. The per-tenant connection cap is unchanged.
 *
 * <p>Mirrors the kanban module's
 * {@code KanbanEventBroadcaster} — same {@code SmartLifecycle} shape,
 * same {@code TenantContextPropagator} handling on the heartbeat, same
 * emitter cleanup on send failure.
 *
 * <p>Async fan-out isn't used here — Spring's {@code @EventListener}
 * fires on the publisher thread, which already carries the correct
 * tenant context (see {@code TaskTransitionService} in the kanban
 * module for the analogous flow). The heartbeat scheduler runs on its
 * own single thread wrapped with {@link TenantContextPropagator}.
 *
 * <p>The broadcaster is optional — the whole class only wires when
 * {@code jaiclaw.pipeline.sse.enabled=true} (the default) and Spring
 * WebMVC is on the classpath.
 */
public class PipelineEventBroadcaster implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(PipelineEventBroadcaster.class);

    /**
     * Sentinel pipeline id under which the whole-system stream is
     * registered. Emitters registered with this id receive every event
     * for their tenant.
     */
    public static final String GLOBAL_PIPELINE_ID = "*";

    private final PipelineRegistry registry;
    private final PipelineExecutionTracker tracker;
    private final TenantGuard tenantGuard;
    private final PipelineProperties.SseProperties sseProperties;
    /** Connection-cap bucket for a multi-tenant subscriber that has no tenant. */
    private static final String NO_TENANT_BUCKET = "";

    private final ConcurrentMap<String, List<Subscription>> subscriptions = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Integer> connectionsByTenant = new ConcurrentHashMap<>();
    private final ScheduledExecutorService heartbeatScheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "pipeline-sse-heartbeat");
                t.setDaemon(true);
                return t;
            });
    private volatile boolean running = false;
    /** Tenant filter for snapshot + live events; derived from the guard until replaced. */
    private ExecutionVisibility executionVisibility;

    public PipelineEventBroadcaster(PipelineRegistry registry,
                                    PipelineExecutionTracker tracker,
                                    TenantGuard tenantGuard,
                                    PipelineProperties.SseProperties sseProperties) {
        this.registry = registry;
        this.tracker = tracker;
        this.tenantGuard = tenantGuard;
        this.sseProperties = sseProperties;
        this.executionVisibility = ExecutionVisibility.of(tenantGuard);
    }

    /**
     * Replaces the visibility derived from the constructor's {@link TenantGuard}
     * with a shared one (which also honours the authenticated principal's
     * tenant). Null keeps the current one.
     */
    public void setExecutionVisibility(ExecutionVisibility executionVisibility) {
        if (executionVisibility != null) {
            this.executionVisibility = executionVisibility;
        }
    }

    /**
     * Register a new emitter for the given pipeline id (use
     * {@link #GLOBAL_PIPELINE_ID} for the whole-system stream). When
     * {@code jaiclaw.pipeline.sse.include-snapshot=true} (default), the
     * emitter receives an initial {@code snapshot} event carrying the
     * pipeline's definition + recent executions so a UI can render
     * immediately.
     *
     * @return the same emitter, or {@code null} if the per-tenant
     *         connection cap would be exceeded (caller should map to
     *         HTTP 429)
     */
    public SseEmitter register(String pipelineId, SseEmitter emitter) {
        Objects.requireNonNull(pipelineId, "pipelineId");
        // SEV-063: capture what this subscriber may see once, at subscribe time.
        ExecutionVisibility.Scope scope = executionVisibility.forCurrentCaller();
        String bucket = connectionBucket(scope);
        int after = connectionsByTenant.merge(bucket, 1, Integer::sum);
        if (after > sseProperties.maxConnections()) {
            connectionsByTenant.merge(bucket, -1, Integer::sum);
            log.debug("Rejecting SSE connect for tenant {} — at max ({})",
                    bucket, sseProperties.maxConnections());
            return null;
        }
        Subscription subscription = new Subscription(pipelineId, emitter, scope, bucket);
        subscriptions.computeIfAbsent(pipelineId, k -> new CopyOnWriteArrayList<>()).add(subscription);
        emitter.onCompletion(() -> deregister(subscription));
        emitter.onTimeout(() -> deregister(subscription));
        emitter.onError(throwable -> deregister(subscription));
        if (sseProperties.includeSnapshot()) {
            sendInitialSnapshot(emitter, pipelineId, scope);
        }
        return emitter;
    }

    // ── Event listeners — one per typed event record ────────────────

    @EventListener
    public void onExecutionStarted(PipelineExecutionStartedEvent e) {
        fanOut(e.pipelineId(), e.tenantId(), "execution-started", e);
    }

    @EventListener
    public void onExecutionCompleted(PipelineExecutionCompletedEvent e) {
        fanOut(e.pipelineId(), e.tenantId(), "execution-completed", e);
    }

    @EventListener
    public void onExecutionFailed(PipelineExecutionFailedEvent e) {
        fanOut(e.pipelineId(), e.tenantId(), "execution-failed", e);
    }

    @EventListener
    public void onStageStarted(PipelineStageStartedEvent e) {
        fanOut(e.pipelineId(), e.tenantId(), "stage-started", e);
    }

    @EventListener
    public void onStageCompleted(PipelineStageCompletedEvent e) {
        fanOut(e.pipelineId(), e.tenantId(), "stage-completed", e);
    }

    @EventListener
    public void onStageFailed(PipelineStageFailedEvent e) {
        fanOut(e.pipelineId(), e.tenantId(), "stage-failed", e);
    }

    /**
     * Fan an event out to every subscription under either the exact
     * pipeline id or the global sentinel whose scope may see the event's
     * tenant (SEV-063).
     */
    private void fanOut(String pipelineId, String tenantId, String eventName, HookEvent payload) {
        if (pipelineId != null) {
            sendTo(pipelineId, tenantId, eventName, payload);
        }
        sendTo(GLOBAL_PIPELINE_ID, tenantId, eventName, payload);
    }

    private void sendTo(String subscriptionKey, String eventTenantId, String eventName, Object payload) {
        List<Subscription> targets = subscriptions.get(subscriptionKey);
        if (targets == null || targets.isEmpty()) return;
        for (Subscription subscription : new ArrayList<>(targets)) {
            if (!subscription.scope().canSeeTenant(eventTenantId)) {
                continue;
            }
            try {
                subscription.emitter().send(SseEmitter.event().name(eventName).data(payload));
            } catch (IOException | IllegalStateException ex) {
                log.debug("Dropping SSE emitter due to send failure: {}", ex.getMessage());
                deregister(subscription);
            }
        }
    }

    public int connectionsForCurrentTenant() {
        return connectionsByTenant.getOrDefault(
                connectionBucket(executionVisibility.forCurrentCaller()), 0);
    }

    public int totalConnections() {
        return subscriptions.values().stream().mapToInt(List::size).sum();
    }

    // ── SmartLifecycle ──────────────────────────────────────────────

    @Override
    public synchronized void start() {
        if (running) return;
        long interval = Math.max(1, sseProperties.heartbeatSeconds());
        heartbeatScheduler.scheduleAtFixedRate(
                TenantContextPropagator.wrap(this::heartbeatAllEmitters),
                interval, interval, TimeUnit.SECONDS);
        running = true;
    }

    @Override
    public synchronized void stop() {
        if (!running) return;
        running = false;
        heartbeatScheduler.shutdownNow();
        subscriptions.values().forEach(list -> list.forEach(sub -> sub.emitter().complete()));
        subscriptions.clear();
        connectionsByTenant.clear();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        // Stop before Tomcat winds down, matching kanban's ordering.
        return Integer.MAX_VALUE - 100;
    }

    // ── helpers ─────────────────────────────────────────────────────

    private void heartbeatAllEmitters() {
        for (List<Subscription> list : subscriptions.values()) {
            for (Subscription subscription : new ArrayList<>(list)) {
                try {
                    subscription.emitter().send(SseEmitter.event().comment("hb"));
                } catch (IOException | IllegalStateException e) {
                    deregister(subscription);
                }
            }
        }
    }

    private void sendInitialSnapshot(SseEmitter emitter, String pipelineId, ExecutionVisibility.Scope scope) {
        try {
            Map<String, Object> snapshot = buildSnapshot(pipelineId, scope);
            emitter.send(SseEmitter.event().name("snapshot").data(snapshot));
        } catch (IOException | IllegalStateException e) {
            log.debug("Initial pipeline snapshot send failed: {}", e.getMessage());
        }
    }

    /**
     * Build the initial snapshot payload for an emitter. For a specific
     * pipeline id, includes that pipeline's definition + its recent
     * executions. For {@link #GLOBAL_PIPELINE_ID}, includes every
     * registered pipeline id (definitions only — not their history, to
     * keep the initial event bounded). Executions are limited to what
     * {@code scope} may see.
     */
    private Map<String, Object> buildSnapshot(String pipelineId, ExecutionVisibility.Scope scope) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pipelineId", pipelineId);
        if (GLOBAL_PIPELINE_ID.equals(pipelineId)) {
            List<Map<String, Object>> pipelines = new ArrayList<>();
            if (registry != null) {
                registry.getAll().forEach(def -> {
                    Map<String, Object> summary = new LinkedHashMap<>();
                    summary.put("id", def.id());
                    summary.put("name", def.name());
                    summary.put("stageCount", def.stages() == null ? 0 : def.stages().size());
                    pipelines.add(summary);
                });
            }
            out.put("pipelines", pipelines);
        } else if (registry != null) {
            PipelineDefinition def = registry.get(pipelineId);
            if (def != null) {
                Map<String, Object> summary = new LinkedHashMap<>();
                summary.put("id", def.id());
                summary.put("name", def.name());
                summary.put("stageCount", def.stages() == null ? 0 : def.stages().size());
                if (def.stages() != null) {
                    summary.put("stageNames", def.stages().stream().map(s -> s.name()).toList());
                }
                out.put("definition", summary);
            }
            if (tracker != null) {
                // SEV-063: only this subscriber's tenant's executions.
                List<PipelineExecutionSummary> recent = scope.recent(tracker, pipelineId);
                out.put("recentExecutions", recent);
            }
        }
        return out;
    }

    private void deregister(Subscription subscription) {
        List<Subscription> list = subscriptions.get(subscription.pipelineId());
        if (list != null && list.remove(subscription)) {
            connectionsByTenant.merge(subscription.connectionBucket(), -1, (oldValue, delta) -> {
                int next = oldValue + delta;
                return next <= 0 ? null : next;
            });
            if (list.isEmpty()) subscriptions.remove(subscription.pipelineId(), list);
        }
    }

    /**
     * The per-tenant connection-cap bucket. Multi-tenant: the subscriber's
     * tenant (or a shared no-tenant bucket). Single-tenant: as before 2.0.0 —
     * the thread's tenant if any, else the default tenant id.
     */
    private String connectionBucket(ExecutionVisibility.Scope scope) {
        if (executionVisibility.isMultiTenant()) {
            return scope.tenantId() != null ? scope.tenantId() : NO_TENANT_BUCKET;
        }
        if (TenantContextHolder.get() != null && TenantContextHolder.get().getTenantId() != null) {
            return TenantContextHolder.get().getTenantId();
        }
        return tenantGuard != null ? tenantGuard.getProperties().defaultTenantId() : "default";
    }

    /** One subscriber: its emitter plus the scope captured when it connected. */
    private record Subscription(String pipelineId, SseEmitter emitter,
                                ExecutionVisibility.Scope scope, String connectionBucket) {
        Subscription {
            Objects.requireNonNull(pipelineId, "pipelineId");
            Objects.requireNonNull(emitter, "emitter");
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(connectionBucket, "connectionBucket");
        }
    }
}
