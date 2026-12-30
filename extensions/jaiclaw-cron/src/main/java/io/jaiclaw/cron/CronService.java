package io.jaiclaw.cron;

import io.jaiclaw.core.model.CronJob;
import io.jaiclaw.core.model.CronJobResult;
import io.jaiclaw.core.ops.EmergencyStop;
import io.jaiclaw.core.tenant.DefaultTenantContext;
import io.jaiclaw.core.tenant.TenantContext;
import io.jaiclaw.core.tenant.TenantContextHolder;
import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.cron.delivery.CronDeliveryHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Manages cron job scheduling: start/stop/pause jobs, compute next run times.
 * Timers run on a {@link ScheduledExecutorService} backed by virtual threads.
 *
 * <h2>Job kinds</h2>
 * <ul>
 *   <li><b>Recurring</b> — {@link CronJob#schedule()} holds a cron expression (see
 *       {@link CronExpression}). Invalid expressions are rejected by {@link #addJob}.</li>
 *   <li><b>One-shot</b> — {@link CronJob#runAt()} is set. The job fires once; afterwards it is
 *       saved disabled with {@code lastRunAt} set, or removed when
 *       {@link CronJob#removeOnComplete()} is true. A {@code runAt} already in the past fires
 *       immediately, unless it is older than the missed-run grace (default 1h), in which case the
 *       job is disabled and a WARN is logged.</li>
 *   <li><b>Task jobs</b> — registered with {@link #addTask(CronJob, CronTask)}: a code handler
 *       runs instead of the agent prompt. Task jobs are kept in memory only (not written to the
 *       {@link CronJobStore}) and must be registered again on every startup.</li>
 * </ul>
 *
 * <p>After every run the registered {@link CronDeliveryHandler}s are called with the result.
 *
 * <h2>Timeouts and overlap</h2>
 * Each run executes on its own virtual thread. When {@code jobTimeoutSeconds > 0} and a run
 * takes longer, the run's thread is interrupted and the run is recorded as a
 * {@link CronJobResult.Failure} ("timed out after Ns"); delivery handlers see that failure and
 * the job is rescheduled as usual (a one-shot completes as it would after any other run). The
 * scheduler thread is released at the timeout even if the task ignores the interrupt, so other
 * jobs keep firing. A job never overlaps itself: while an earlier run of the same job is still
 * alive (e.g. a timed-out task that ignored the interrupt), its next occurrence is skipped and
 * rescheduled. {@code jobTimeoutSeconds <= 0} disables the timeout.
 */
public class CronService {

    private static final Logger log = LoggerFactory.getLogger(CronService.class);

    /** Retry interval for one-shot jobs that come due while the emergency stop is engaged. */
    private static final long ESTOP_ONE_SHOT_RETRY_SECONDS = 60;

    private final CronJobStore jobStore;
    private final CronJobExecutor executor;
    private final CronScheduleComputer scheduleComputer;
    private final int maxConcurrentJobs;
    private final int jobTimeoutSeconds;
    private final ScheduledExecutorService scheduler;
    private final Map<String, ScheduledFuture<?>> scheduledFutures = new ConcurrentHashMap<>();
    private final List<CronJobResult> history = new CopyOnWriteArrayList<>();
    private final TenantGuard tenantGuard;
    private final List<CronDeliveryHandler> deliveryHandlers = new CopyOnWriteArrayList<>();
    /** In-memory task handlers, keyed by job id. */
    private final Map<String, CronTask> tasks = new ConcurrentHashMap<>();
    /** In-memory task jobs (never written to the job store), keyed by job id. */
    private final Map<String, CronJob> taskJobs = new ConcurrentHashMap<>();
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private volatile Duration missedRunGrace = Duration.ofHours(1);
    private volatile int maxHistory = 1000;
    /**
     * Optional global emergency stop. Null means "never paused" — the behaviour
     * of every release before 1.2.0.
     */
    private EmergencyStop emergencyStop;
    /**
     * Job ids already logged as skipped during the current engagement. Cleared
     * on release so the next pause logs afresh — one line per job per pause,
     * rather than one line per job per tick.
     */
    private final Set<String> estopSkipLogged = ConcurrentHashMap.newKeySet();
    /** Job id → token of the run currently executing (cleared when its thread actually ends). */
    private final Map<String, Object> runningJobs = new ConcurrentHashMap<>();

    public CronService(CronJobStore jobStore, CronJobExecutor executor,
                       int maxConcurrentJobs, int jobTimeoutSeconds) {
        this(jobStore, executor, maxConcurrentJobs, jobTimeoutSeconds, null);
    }

    public CronService(CronJobStore jobStore, CronJobExecutor executor,
                       int maxConcurrentJobs, int jobTimeoutSeconds,
                       TenantGuard tenantGuard) {
        this(jobStore, executor, maxConcurrentJobs, jobTimeoutSeconds, tenantGuard, List.of());
    }

    public CronService(CronJobStore jobStore, CronJobExecutor executor,
                       int maxConcurrentJobs, int jobTimeoutSeconds,
                       TenantGuard tenantGuard, List<CronDeliveryHandler> deliveryHandlers) {
        this.jobStore = jobStore;
        this.executor = executor;
        this.scheduleComputer = new CronScheduleComputer();
        this.maxConcurrentJobs = maxConcurrentJobs;
        this.jobTimeoutSeconds = jobTimeoutSeconds;
        this.tenantGuard = tenantGuard;
        if (deliveryHandlers != null) this.deliveryHandlers.addAll(deliveryHandlers);
        this.scheduler = Executors.newScheduledThreadPool(maxConcurrentJobs,
                Thread.ofVirtual().name("cron-", 0).factory());
    }

    // --- configuration ---

    /** Adds a handler called after every run. */
    public void addDeliveryHandler(CronDeliveryHandler handler) {
        deliveryHandlers.add(Objects.requireNonNull(handler, "handler"));
    }

    public List<CronDeliveryHandler> getDeliveryHandlers() {
        return List.copyOf(deliveryHandlers);
    }

    /**
     * How late a one-shot job may still fire. A one-shot whose {@code runAt} is further in the
     * past than this (typically discovered at startup) is disabled instead of run.
     */
    public void setMissedRunGrace(Duration missedRunGrace) {
        this.missedRunGrace = missedRunGrace == null ? Duration.ofHours(1) : missedRunGrace;
    }

    public Duration getMissedRunGrace() {
        return missedRunGrace;
    }

    /** Maximum number of results kept in the in-memory history (oldest dropped first). */
    public void setMaxHistory(int maxHistory) {
        this.maxHistory = Math.max(1, maxHistory);
    }

    /**
     * Wires the global emergency stop. Optional; a null stop disables the check.
     */
    public void setEmergencyStop(EmergencyStop emergencyStop) {
        this.emergencyStop = emergencyStop;
    }

    // --- lifecycle ---

    /** Schedules every enabled stored job. Idempotent — later calls do nothing. */
    public void start() {
        if (!started.compareAndSet(false, true)) return;
        log.info("Starting cron service with {} jobs", jobStore.size());
        for (CronJob job : jobStore.listEnabled()) {
            try {
                scheduleJob(job);
            } catch (RuntimeException e) {
                log.warn("Not scheduling stored cron job '{}' ({}): {}", job.name(), job.id(), e.getMessage());
            }
        }
    }

    /** Cancels all timers and shuts the scheduler down. Idempotent. */
    public void stop() {
        if (!stopped.compareAndSet(false, true)) return;
        scheduledFutures.values().forEach(f -> f.cancel(false));
        scheduledFutures.clear();
        scheduler.shutdown();
        log.info("Cron service stopped");
    }

    public boolean isStarted() {
        return started.get() && !stopped.get();
    }

    // --- job management ---

    /**
     * Validates, stores and (when enabled) schedules a job.
     *
     * @throws IllegalArgumentException when the job has neither a valid schedule nor a
     *                                  {@code runAt}, or its time zone is invalid
     */
    public CronJob addJob(CronJob job) {
        validate(job);
        // Stamp tenantId in MULTI mode
        if (tenantGuard != null && tenantGuard.isMultiTenant() && job.tenantId() == null) {
            job = job.withTenantId(tenantGuard.resolveTenantIdForStorage());
        }
        CronJob withNext = job.withNextRunAt(job.enabled() ? computeNext(job, Instant.now()) : null);
        persist(withNext);
        return withNext.enabled() ? scheduleJob(withNext) : withNext;
    }

    /**
     * Registers a code task job: {@code task} runs instead of an agent prompt, through the same
     * scheduling, history and delivery path. The job needs a {@code schedule} or {@code runAt};
     * {@code prompt} may be null. The job and its handler live in memory only — they are not
     * written to the {@link CronJobStore} — so register them again on each startup.
     * Registering an existing id replaces the previous job and handler.
     *
     * @throws IllegalArgumentException when the schedule / runAt / time zone is invalid
     */
    public CronJob addTask(CronJob job, CronTask task) {
        Objects.requireNonNull(task, "task");
        if (job.id() == null || job.id().isBlank()) {
            throw new IllegalArgumentException("Task jobs need a stable id");
        }
        validate(job);
        if (tenantGuard != null && tenantGuard.isMultiTenant() && job.tenantId() == null) {
            job = job.withTenantId(tenantGuard.resolveTenantIdForStorage());
        }
        tasks.put(job.id(), task);
        CronJob withNext = job.withNextRunAt(job.enabled() ? computeNext(job, Instant.now()) : null);
        taskJobs.put(withNext.id(), withNext);
        if (withNext.enabled()) return scheduleJob(withNext);
        cancelScheduled(withNext.id());
        return withNext;
    }

    /** True when {@code jobId} is a task job registered via {@link #addTask}. */
    public boolean isTask(String jobId) {
        return tasks.containsKey(jobId);
    }

    public boolean removeJob(String jobId) {
        verifyTenantAccess(jobId);
        cancelScheduled(jobId);
        tasks.remove(jobId);
        boolean removedTask = taskJobs.remove(jobId) != null;
        return jobStore.remove(jobId) || removedTask;
    }

    public List<CronJob> listJobs() {
        List<CronJob> all = new ArrayList<>(jobStore.listAll());
        all.addAll(taskJobs.values());
        if (tenantGuard != null && tenantGuard.isMultiTenant()) {
            String tenantId = tenantGuard.requireTenantIfMulti();
            return all.stream()
                    .filter(j -> tenantId.equals(j.tenantId()))
                    .toList();
        }
        return List.copyOf(all);
    }

    public Optional<CronJob> getJob(String jobId) {
        Optional<CronJob> job = lookup(jobId);
        if (tenantGuard != null && tenantGuard.isMultiTenant() && job.isPresent()) {
            String tenantId = tenantGuard.requireTenantIfMulti();
            if (!tenantId.equals(job.get().tenantId())) {
                return Optional.empty();
            }
        }
        return job;
    }

    /**
     * Runs a job immediately, outside its schedule, under the same timeout. Does not disable
     * one-shot jobs. Returns a failure without running when the job is already running.
     */
    public CronJobResult runNow(String jobId) {
        Optional<CronJob> job = getJob(jobId);
        if (job.isEmpty()) {
            return new CronJobResult.Failure(jobId, UUID.randomUUID().toString(),
                    "Job not found", Instant.now());
        }
        CronJobResult result = executeWithTimeout(job.get());
        if (result == null) {
            return new CronJobResult.Failure(jobId, UUID.randomUUID().toString(),
                    "Job is already running", Instant.now());
        }
        recordHistory(result);
        persist(job.get().withLastRunAt(Instant.now()));
        deliver(job.get(), result);
        return result;
    }

    public List<CronJobResult> getHistory(String jobId) {
        // In MULTI mode, verify the job belongs to the current tenant before returning history
        if (tenantGuard != null && tenantGuard.isMultiTenant()) {
            Optional<CronJob> job = getJob(jobId);
            if (job.isEmpty()) return List.of();
        }
        return history.stream()
                .filter(r -> jobId(r).equals(jobId))
                .toList();
    }

    public List<CronJobResult> getFullHistory() {
        if (tenantGuard != null && tenantGuard.isMultiTenant()) {
            // Filter history to only include results for jobs owned by the current tenant
            Set<String> tenantJobIds = listJobs().stream()
                    .map(CronJob::id)
                    .collect(java.util.stream.Collectors.toSet());
            return history.stream()
                    .filter(r -> tenantJobIds.contains(jobId(r)))
                    .toList();
        }
        return List.copyOf(history);
    }

    // --- internals ---

    private void validate(CronJob job) {
        Objects.requireNonNull(job, "job");
        String label = "Cron job '" + (job.name() != null ? job.name() : job.id()) + "'";
        try {
            CronScheduleComputer.toZone(job.timezone());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(label + ": " + e.getMessage(), e);
        }
        if (job.oneShot()) return; // runAt wins; schedule is ignored
        if (job.schedule() == null || job.schedule().isBlank()) {
            throw new IllegalArgumentException(label + " needs a cron 'schedule' or a one-shot 'runAt'");
        }
        try {
            scheduleComputer.parse(job.schedule());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(label + ": " + e.getMessage(), e);
        }
    }

    private Instant computeNext(CronJob job, Instant after) {
        if (job.oneShot()) return job.runAt();
        return scheduleComputer.nextFireTime(job.schedule(), job.timezone(), after).orElse(null);
    }

    private Optional<CronJob> lookup(String jobId) {
        CronJob task = taskJobs.get(jobId);
        return task != null ? Optional.of(task) : jobStore.get(jobId);
    }

    private void persist(CronJob job) {
        if (taskJobs.containsKey(job.id())) {
            taskJobs.put(job.id(), job);
        } else {
            jobStore.save(job);
        }
    }

    private CronJobResult execute(CronJob job) {
        CronTask task = tasks.get(job.id());
        if (task != null) {
            return executor.execute(job, task);
        }
        if (job.prompt() == null || job.prompt().isBlank()) {
            log.warn("Cron job '{}' ({}) has no prompt and no registered task — nothing to run",
                    job.name(), job.id());
            return new CronJobResult.Failure(job.id(), UUID.randomUUID().toString(),
                    "Job has no prompt and no registered task handler", Instant.now());
        }
        return executor.execute(job);
    }

    /** Timeout applied to each run, in seconds; {@code <= 0} means no timeout. */
    public int getJobTimeoutSeconds() {
        return jobTimeoutSeconds;
    }

    /** True while a run of {@code jobId} is executing (including a timed-out run that has not yet stopped). */
    public boolean isRunning(String jobId) {
        return jobId != null && runningJobs.containsKey(jobId);
    }

    /**
     * Runs the job on its own virtual thread and waits at most {@code jobTimeoutSeconds}.
     *
     * @return the result, a timeout failure, or {@code null} when an earlier run of the same
     *         job is still executing (the caller skips this run)
     */
    private CronJobResult executeWithTimeout(CronJob job) {
        String key = job.id() != null ? job.id() : "name:" + job.name();
        Object token = new Object();
        if (runningJobs.putIfAbsent(key, token) != null) {
            log.warn("Cron job '{}' (id={}) is still running from an earlier run — skipping this run",
                    job.name(), job.id());
            return null;
        }
        CompletableFuture<CronJobResult> outcome = new CompletableFuture<>();
        TenantContext callerTenant = TenantContextHolder.get();
        Thread worker;
        try {
            worker = Thread.ofVirtual().name("cron-run-" + key).start(() -> {
                if (callerTenant != null) TenantContextHolder.set(callerTenant);
                try {
                    outcome.complete(execute(job));
                } catch (Throwable t) {
                    outcome.completeExceptionally(t);
                } finally {
                    runningJobs.remove(key, token);
                    if (callerTenant != null) TenantContextHolder.clear();
                }
            });
        } catch (RuntimeException | Error e) {
            runningJobs.remove(key, token);
            throw e;
        }
        try {
            return jobTimeoutSeconds > 0
                    ? outcome.get(jobTimeoutSeconds, TimeUnit.SECONDS)
                    : outcome.get();
        } catch (TimeoutException e) {
            worker.interrupt();
            String message = "timed out after " + jobTimeoutSeconds + "s";
            log.warn("Cron job '{}' (id={}) {} — run cancelled", job.name(), job.id(), message);
            return new CronJobResult.Failure(job.id(), UUID.randomUUID().toString(), message, Instant.now());
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) throw re;
            if (cause instanceof Error err) throw err;
            throw new IllegalStateException(cause);
        } catch (InterruptedException e) {
            worker.interrupt();
            Thread.currentThread().interrupt();
            return new CronJobResult.Failure(job.id(), UUID.randomUUID().toString(),
                    "interrupted (cron service stopping)", Instant.now());
        }
    }

    /** Schedules the job's next run; returns the job as now stored (a stale one-shot comes back disabled). */
    private CronJob scheduleJob(CronJob job) {
        cancelScheduled(job.id());
        Instant now = Instant.now();
        Instant nextRun;
        if (job.oneShot()) {
            if (job.lastRunAt() != null && !job.lastRunAt().isBefore(job.runAt())) {
                log.debug("One-shot job '{}' already ran at {} — not scheduling", job.name(), job.lastRunAt());
                return job;
            }
            nextRun = job.runAt();
            if (nextRun.isBefore(now.minus(missedRunGrace))) {
                log.warn("One-shot cron job '{}' ({}) missed its run time {} by more than {} — disabling it",
                        job.name(), job.id(), nextRun, missedRunGrace);
                CronJob disabled = job.withEnabled(false).withNextRunAt(null);
                persist(disabled);
                return disabled;
            }
            if (nextRun.isBefore(now)) {
                log.info("One-shot cron job '{}' ({}) missed its run time {} — running it now",
                        job.name(), job.id(), nextRun);
            }
        } else {
            nextRun = scheduleComputer.nextFireTime(job.schedule(), job.timezone(), now).orElse(null);
            if (nextRun == null) {
                log.warn("Cron job '{}' ({}) with schedule '{}' has no upcoming fire time — not scheduled",
                        job.name(), job.id(), job.schedule());
                return job;
            }
        }
        long delayMs = Math.max(0, nextRun.toEpochMilli() - System.currentTimeMillis());
        schedule(job.id(), () -> executeAndReschedule(job), delayMs);
        log.debug("Scheduled job '{}' to fire in {}ms", job.name(), delayMs);
        return job;
    }

    private void schedule(String jobId, Runnable body, long delayMs) {
        if (scheduler.isShutdown()) return;
        try {
            ScheduledFuture<?> future = scheduler.schedule(body, delayMs, TimeUnit.MILLISECONDS);
            scheduledFutures.put(jobId, future);
        } catch (RejectedExecutionException e) {
            log.debug("Scheduler shut down — not scheduling job {}", jobId);
        }
    }

    /**
     * True while the operator has paused the deployment. Due jobs are skipped and
     * rescheduled rather than dropped, so nothing is lost — the job simply fires
     * at its next occurrence once the stop is released.
     */
    private boolean estopSkip(CronJob job) {
        if (emergencyStop == null || !emergencyStop.isEngaged()) {
            if (!estopSkipLogged.isEmpty()) estopSkipLogged.clear();
            return false;
        }
        if (estopSkipLogged.add(job.id())) {
            log.info("ESTOP engaged — skipping cron job '{}' ({}); it will run at its next "
                    + "occurrence after release", job.name(), job.id());
        }
        return true;
    }

    private void executeAndReschedule(CronJob job) {
        if (estopSkip(job)) {
            if (job.oneShot()) {
                // A one-shot has no "next occurrence" — retry shortly instead of dropping it.
                schedule(job.id(), () -> executeAndReschedule(job),
                        TimeUnit.SECONDS.toMillis(ESTOP_ONE_SHOT_RETRY_SECONDS));
                return;
            }
            // Skip the run but keep the schedule alive.
            CronJob rescheduled = job.withNextRunAt(computeNext(job, Instant.now()));
            persist(rescheduled);
            if (rescheduled.enabled()) scheduleJob(rescheduled);
            return;
        }
        CronJobResult result;
        try {
            result = executeWithTimeout(job);
        } catch (RuntimeException e) {
            log.error("Cron job '{}' ({}) threw outside the executor: {}", job.name(), job.id(), e.getMessage(), e);
            result = new CronJobResult.Failure(job.id(), UUID.randomUUID().toString(),
                    String.valueOf(e.getMessage()), Instant.now());
        }
        if (result == null) {
            // The previous run of this job is still alive — skip, never overlap it.
            if (job.oneShot()) {
                schedule(job.id(), () -> executeAndReschedule(job),
                        TimeUnit.SECONDS.toMillis(ESTOP_ONE_SHOT_RETRY_SECONDS));
            } else {
                CronJob rescheduled = job.withNextRunAt(computeNext(job, Instant.now()));
                persist(rescheduled);
                if (rescheduled.enabled()) scheduleJob(rescheduled);
            }
            return;
        }
        recordHistory(result);

        Instant ranAt = Instant.now();
        if (job.oneShot()) {
            completeOneShot(job, ranAt);
        } else {
            CronJob updated = job.withLastRunAt(ranAt).withNextRunAt(computeNext(job, ranAt));
            persist(updated);
            if (updated.enabled()) scheduleJob(updated);
        }
        deliver(job, result);
    }

    private void completeOneShot(CronJob job, Instant ranAt) {
        if (job.removeOnComplete()) {
            cancelScheduled(job.id());
            tasks.remove(job.id());
            if (taskJobs.remove(job.id()) == null) {
                asTenant(job.tenantId(), () -> jobStore.remove(job.id()));
            }
            log.info("One-shot cron job '{}' ({}) completed and was removed", job.name(), job.id());
        } else {
            persist(job.withLastRunAt(ranAt).withEnabled(false).withNextRunAt(null));
            log.info("One-shot cron job '{}' ({}) completed and was disabled", job.name(), job.id());
        }
    }

    private void deliver(CronJob job, CronJobResult result) {
        for (CronDeliveryHandler handler : deliveryHandlers) {
            try {
                handler.deliver(job, result);
            } catch (Exception e) {
                log.warn("Cron delivery handler {} failed for job '{}' ({}): {}",
                        handler.getClass().getSimpleName(), job.name(), job.id(), e.getMessage(), e);
            }
        }
    }

    private void recordHistory(CronJobResult result) {
        history.add(result);
        int overflow = history.size() - maxHistory;
        for (int i = 0; i < overflow; i++) {
            history.remove(0);
        }
    }

    /** Runs a store operation under the job's tenant so MULTI-mode stores accept it off-request. */
    private <T> T asTenant(String tenantId, Supplier<T> body) {
        if (tenantId == null || tenantId.isBlank()) return body.get();
        TenantContext previous = TenantContextHolder.get();
        TenantContextHolder.set(new DefaultTenantContext(tenantId, tenantId));
        try {
            return body.get();
        } finally {
            if (previous != null) TenantContextHolder.set(previous);
            else TenantContextHolder.clear();
        }
    }

    private void verifyTenantAccess(String jobId) {
        if (tenantGuard == null || !tenantGuard.isMultiTenant()) return;
        Optional<CronJob> job = lookup(jobId);
        if (job.isPresent()) {
            String tenantId = tenantGuard.requireTenantIfMulti();
            if (!tenantId.equals(job.get().tenantId())) {
                throw new IllegalStateException(
                        "Cross-tenant access denied for cron job " + jobId);
            }
        }
    }

    private void cancelScheduled(String jobId) {
        ScheduledFuture<?> existing = scheduledFutures.remove(jobId);
        if (existing != null) existing.cancel(false);
    }

    private String jobId(CronJobResult result) {
        return switch (result) {
            case CronJobResult.Success s -> s.jobId();
            case CronJobResult.Failure f -> f.jobId();
        };
    }
}
