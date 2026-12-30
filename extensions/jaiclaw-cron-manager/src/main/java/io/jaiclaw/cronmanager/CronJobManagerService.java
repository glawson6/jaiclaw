package io.jaiclaw.cronmanager;

import io.jaiclaw.core.model.CronJob;
import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.cron.CronService;
import io.jaiclaw.cronmanager.batch.CronBatchJobFactory;
import io.jaiclaw.cronmanager.model.CronExecutionRecord;
import io.jaiclaw.cronmanager.model.CronJobDefinition;
import io.jaiclaw.cronmanager.persistence.CronExecutionStore;
import io.jaiclaw.cronmanager.persistence.CronJobDefinitionStore;
import io.jaiclaw.cronmanager.policy.JobToolProfilePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobLauncher;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Central orchestrator coordinating cron job management: CRUD operations,
 * scheduling via {@link CronService}, execution via Spring Batch, and
 * persistent history via {@link CronExecutionStore}.
 */
public class CronJobManagerService {

    private static final Logger log = LoggerFactory.getLogger(CronJobManagerService.class);

    private final CronJobDefinitionStore definitionStore;
    private final CronExecutionStore executionStore;
    private final CronService cronService;
    private final CronBatchJobFactory batchJobFactory;
    private final JobLauncher jobLauncher;
    private final TenantGuard tenantGuard;
    /** Caps a new job's tool profile (SEV-067); replaced by {@link #setToolProfilePolicy}. */
    private JobToolProfilePolicy toolProfilePolicy = JobToolProfilePolicy.defaults();

    public CronJobManagerService(CronJobDefinitionStore definitionStore,
                                 CronExecutionStore executionStore,
                                 CronService cronService,
                                 CronBatchJobFactory batchJobFactory,
                                 JobLauncher jobLauncher) {
        this(definitionStore, executionStore, cronService, batchJobFactory, jobLauncher, null);
    }

    public CronJobManagerService(CronJobDefinitionStore definitionStore,
                                 CronExecutionStore executionStore,
                                 CronService cronService,
                                 CronBatchJobFactory batchJobFactory,
                                 JobLauncher jobLauncher,
                                 TenantGuard tenantGuard) {
        this.definitionStore = definitionStore;
        this.executionStore = executionStore;
        this.cronService = cronService;
        this.batchJobFactory = batchJobFactory;
        this.jobLauncher = jobLauncher;
        this.tenantGuard = tenantGuard;
    }

    /**
     * Initialize on startup: crash recovery + load enabled jobs into scheduler.
     */
    public void initialize() {
        // Crash recovery: mark orphaned STARTED executions as FAILED
        List<CronExecutionRecord> orphaned = executionStore.findStartedButNotCompleted();
        for (CronExecutionRecord record : orphaned) {
            log.warn("Marking orphaned execution as FAILED: runId={}, jobId={}",
                    record.runId(), record.jobId());
            executionStore.updateStatus(record.runId(), CronExecutionRecord.STATUS_FAILED,
                    "Process terminated during execution (crash recovery)", Instant.now());
        }
        if (!orphaned.isEmpty()) {
            log.info("Crash recovery: marked {} orphaned executions as FAILED", orphaned.size());
        }

        // Start the scheduler with enabled jobs
        cronService.start();
        log.info("Cron Job Manager initialized with {} jobs ({} enabled)",
                definitionStore.findAll().size(), definitionStore.findEnabled().size());
    }

    /**
     * Create a new cron job definition and schedule it if enabled.
     * Recurring jobs need a valid cron {@code schedule}; one-shot jobs set {@code runAt} instead
     * (and may set {@code removeOnComplete}). Results are delivered to the job's
     * {@code deliveryChannel}/{@code deliveryTarget} by the registered delivery handlers.
     *
     * @throws IllegalArgumentException when the schedule, runAt or time zone is invalid —
     *                                  nothing is stored in that case
     */
    public CronJobDefinition createJob(CronJobDefinition definition) {
        definition = toolProfilePolicy.enforceOnCreate(definition);
        CronJob cronJob = definition.cronJob();
        // Assign ID if not set
        if (cronJob.id() == null || cronJob.id().isBlank()) {
            cronJob = cronJob.withId(UUID.randomUUID().toString());
            definition = definition.withCronJob(cronJob);
        }

        // Save first so the H2-backed CronJobStore keeps the extended metadata
        definitionStore.save(definition);

        // Schedule via CronService (which also validates and computes nextRunAt)
        CronJob scheduled;
        try {
            scheduled = cronService.addJob(cronJob);
        } catch (IllegalArgumentException e) {
            definitionStore.deleteById(cronJob.id());
            throw e;
        }
        definition = definition.withCronJob(scheduled);
        definitionStore.save(definition);

        log.info("Created cron job: {} (id={}, {})", cronJob.name(), cronJob.id(),
                cronJob.oneShot() ? "runAt=" + cronJob.runAt() : "schedule=" + cronJob.schedule());
        return definition;
    }

    /**
     * Get a job definition by ID. In MULTI mode, the definition store filters by tenant.
     */
    public Optional<CronJobDefinition> getJob(String jobId) {
        Optional<CronJobDefinition> def = definitionStore.findById(jobId);
        // Defense-in-depth: verify tenant on the returned definition
        if (def.isPresent() && tenantGuard != null && tenantGuard.isMultiTenant()) {
            String tenantId = tenantGuard.requireTenantIfMulti();
            if (!tenantId.equals(def.get().cronJob().tenantId())) {
                return Optional.empty();
            }
        }
        return def;
    }

    /**
     * List all job definitions. In MULTI mode, the definition store filters by tenant.
     */
    public List<CronJobDefinition> listJobs() {
        return definitionStore.findAll();
    }

    /**
     * Delete a job by ID. In MULTI mode, validates tenant before deleting.
     */
    public boolean deleteJob(String jobId) {
        // Verify tenant access before delete
        if (tenantGuard != null && tenantGuard.isMultiTenant()) {
            Optional<CronJobDefinition> def = definitionStore.findById(jobId);
            if (def.isEmpty()) return false;
        }
        cronService.removeJob(jobId);
        boolean deleted = definitionStore.deleteById(jobId);
        if (deleted) {
            log.info("Deleted cron job: {}", jobId);
        }
        return deleted;
    }

    /**
     * Execute a job immediately via Spring Batch.
     */
    public String runNow(String jobId) {
        Optional<CronJobDefinition> optDef = definitionStore.findById(jobId);
        if (optDef.isEmpty()) {
            throw new IllegalArgumentException("Job not found: " + jobId);
        }

        CronJobDefinition jobDef = optDef.get();
        String runId = UUID.randomUUID().toString();

        try {
            Job batchJob = batchJobFactory.createJob(jobDef, runId);
            JobParameters params = new JobParametersBuilder()
                    .addString("runId", runId)
                    .addString("jobId", jobId)
                    .addLong("timestamp", System.currentTimeMillis())
                    .toJobParameters();

            jobLauncher.run(batchJob, params);
            log.info("Launched immediate execution for job '{}' (runId={})",
                    jobDef.cronJob().name(), runId);
            return runId;
        } catch (Exception e) {
            log.error("Failed to launch immediate execution for job '{}'",
                    jobDef.cronJob().name(), e);
            throw new RuntimeException("Failed to launch job: " + e.getMessage(), e);
        }
    }

    /**
     * Get execution history for a specific job.
     */
    public List<CronExecutionRecord> getJobHistory(String jobId, int limit) {
        return executionStore.findByJobId(jobId, limit);
    }

    /**
     * Pause a job (disable scheduling).
     */
    public boolean pauseJob(String jobId) {
        Optional<CronJobDefinition> optDef = definitionStore.findById(jobId);
        if (optDef.isEmpty()) return false;

        definitionStore.updateEnabled(jobId, false);

        // Update the CronJob in CronService
        CronJobDefinition def = optDef.get();
        CronJob disabled = def.cronJob().withEnabled(false);
        cronService.removeJob(jobId);
        // Re-save with updated enabled state so CronService store stays in sync
        cronService.addJob(disabled);

        log.info("Paused cron job: {} (id={})", def.cronJob().name(), jobId);
        return true;
    }

    /**
     * Resume a paused job (re-enable scheduling).
     */
    public boolean resumeJob(String jobId) {
        Optional<CronJobDefinition> optDef = definitionStore.findById(jobId);
        if (optDef.isEmpty()) return false;

        definitionStore.updateEnabled(jobId, true);

        // Update and reschedule via CronService
        CronJobDefinition def = optDef.get();
        CronJob enabled = def.cronJob().withEnabled(true);
        cronService.removeJob(jobId);
        cronService.addJob(enabled);

        log.info("Resumed cron job: {} (id={})", def.cronJob().name(), jobId);
        return true;
    }

    /**
     * Policy that caps a new job's tool profile at the caller's profile and the operator
     * ceiling (SEV-067). Defaults to {@link JobToolProfilePolicy#defaults()}.
     */
    public void setToolProfilePolicy(JobToolProfilePolicy toolProfilePolicy) {
        this.toolProfilePolicy = toolProfilePolicy != null ? toolProfilePolicy : JobToolProfilePolicy.defaults();
    }

    /**
     * Gracefully shut down the scheduler.
     */
    public void shutdown() {
        cronService.stop();
        log.info("Cron Job Manager shut down");
    }
}
