package io.jaiclaw.cronmanager.agent;

import io.jaiclaw.agent.AgentRuntime;
import io.jaiclaw.agent.session.SessionManager;
import io.jaiclaw.cron.agent.AgentCronRunner;
import io.jaiclaw.cronmanager.model.CronJobDefinition;
import io.jaiclaw.cronmanager.policy.JobToolProfilePolicy;

import java.util.UUID;

/**
 * Creates per-execution agent sessions and runs the job's prompt through the agent runtime.
 * Each execution gets a fresh session key: {@code cron:{jobId}:{runId}}.
 * <p>
 * Delegates to jaiclaw-cron's {@link AgentCronRunner}, adding the per-job tool profile from the
 * {@link CronJobDefinition}.
 */
public class CronAgentFactory {

    private final AgentCronRunner runner;
    /** Caps the stored profile at the operator ceiling at run time (SEV-067). */
    private final JobToolProfilePolicy profilePolicy;

    public CronAgentFactory(SessionManager sessionManager, AgentRuntime agentRuntime) {
        this(sessionManager, agentRuntime, JobToolProfilePolicy.defaults());
    }

    public CronAgentFactory(SessionManager sessionManager, AgentRuntime agentRuntime,
                            JobToolProfilePolicy profilePolicy) {
        this.runner = new AgentCronRunner(sessionManager, agentRuntime);
        this.profilePolicy = profilePolicy != null ? profilePolicy : JobToolProfilePolicy.defaults();
    }


    /**
     * Execute a cron job definition through the agent runtime.
     *
     * @param jobDef the job definition to execute
     * @param runId  unique execution identifier
     * @return the agent's response text
     */
    public String executeJob(CronJobDefinition jobDef, String runId) {
        return runner.run(jobDef.cronJob(), runId, profilePolicy.enforceAtRunTime(jobDef));
    }

    /**
     * Execute a cron job with an auto-generated run ID.
     */
    public String executeJob(CronJobDefinition jobDef) {
        return executeJob(jobDef, UUID.randomUUID().toString());
    }
}
