package io.jaiclaw.cron;

import io.jaiclaw.core.model.CronJob;
import io.jaiclaw.core.model.CronJobResult;
import io.jaiclaw.core.tenant.DefaultTenantContext;
import io.jaiclaw.core.tenant.TenantContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Executes a cron job by running an isolated agent session with the job's prompt.
 * The actual agent invocation is abstracted via a {@code Function<CronJob, String>}
 * so this class has no dependency on AgentRuntime.
 *
 * <h2>Failure logging</h2>
 * A job that keeps failing (for example a task whose backend is down) must not
 * flood the log with a stack trace every tick. The first failure of a job — its
 * first run ever, or its first failure after a success — is logged at ERROR with
 * the full stack trace, so a new kind of breakage is still visible. Every
 * consecutive failure after that is a single WARN line with the job id, name and
 * root-cause message; the stack trace is only logged at DEBUG. The next success
 * logs one INFO "recovered" line and re-arms the ERROR.
 */
public class CronJobExecutor {

    private static final Logger log = LoggerFactory.getLogger(CronJobExecutor.class);

    private final Function<CronJob, String> agentRunner;
    /** Ids of jobs whose most recent run failed (the ERROR has already been logged). */
    private final Set<String> failingJobs = ConcurrentHashMap.newKeySet();

    /**
     * @param agentRunner function that takes a CronJob and returns the agent's response text
     */
    public CronJobExecutor(Function<CronJob, String> agentRunner) {
        this.agentRunner = agentRunner;
    }

    /** Runs the job's prompt through the agent runner. */
    public CronJobResult execute(CronJob job) {
        return run(job, agentRunner::apply);
    }

    /**
     * Runs a code {@link CronTask} for the job instead of the agent runner, with the same
     * tenant-context handling and result mapping.
     */
    public CronJobResult execute(CronJob job, CronTask task) {
        return run(job, task);
    }

    private CronJobResult run(CronJob job, CronTask body) {
        String runId = UUID.randomUUID().toString();
        log.info("Executing cron job '{}' (id={}, runId={})", job.name(), job.id(), runId);

        // Set tenant context from job's tenantId if present
        boolean tenantScoped = job.tenantId() != null && !job.tenantId().isBlank();
        if (tenantScoped) {
            TenantContextHolder.set(new DefaultTenantContext(job.tenantId(), job.tenantId()));
        }

        try {
            String response = body.run(job);
            if (failingJobs.remove(failureKey(job))) {
                log.info("Cron job '{}' (id={}) recovered and completed successfully", job.name(), job.id());
            } else {
                log.info("Cron job '{}' completed successfully", job.name());
            }
            return new CronJobResult.Success(job.id(), runId, response, Instant.now());
        } catch (Exception e) {
            logFailure(job, e);
            String message = e.getMessage() != null ? e.getMessage() : rootCauseMessage(e);
            return new CronJobResult.Failure(job.id(), runId, message, Instant.now());
        } finally {
            if (tenantScoped) {
                TenantContextHolder.clear();
            }
        }
    }

    /** True when the job's most recent run through this executor failed. */
    public boolean isFailing(String jobId) {
        return jobId != null && failingJobs.contains(jobId);
    }

    private static String failureKey(CronJob job) {
        return job.id() != null ? job.id() : "name:" + job.name();
    }

    private void logFailure(CronJob job, Exception e) {
        String cause = rootCauseMessage(e);
        if (Thread.currentThread().isInterrupted() || rootCause(e) instanceof InterruptedException) {
            // Cancelled by the service (timeout or shutdown) — the service logs that once.
            log.debug("Cron job '{}' (id={}) was interrupted: {}", job.name(), job.id(), cause, e);
            return;
        }
        if (failingJobs.add(failureKey(job))) {
            log.error("Cron job '{}' (id={}) failed: {}", job.name(), job.id(), cause, e);
        } else {
            log.warn("Cron job '{}' (id={}) failed again: {}", job.name(), job.id(), cause);
            log.debug("Cron job '{}' (id={}) failure stack trace", job.name(), job.id(), e);
        }
    }

    static Throwable rootCause(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root;
    }

    /** {@code SimpleName: message} of the innermost cause, e.g. {@code ConnectException: Connection refused}. */
    static String rootCauseMessage(Throwable t) {
        Throwable root = rootCause(t);
        String msg = root.getMessage();
        return root.getClass().getSimpleName() + (msg == null || msg.isBlank() ? "" : ": " + msg);
    }
}
