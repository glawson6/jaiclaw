package io.jaiclaw.cron.agent;

import io.jaiclaw.agent.AgentRuntime;
import io.jaiclaw.agent.AgentRuntimeContext;
import io.jaiclaw.agent.session.SessionManager;
import io.jaiclaw.core.model.AgentIdentity;
import io.jaiclaw.core.model.AssistantMessage;
import io.jaiclaw.core.model.CronJob;
import io.jaiclaw.core.model.Session;
import io.jaiclaw.core.tenant.DefaultTenantContext;
import io.jaiclaw.core.tenant.TenantContext;
import io.jaiclaw.core.tenant.TenantContextHolder;
import io.jaiclaw.core.tool.ToolProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;
import io.jaiclaw.cron.CronAgentRunner;

/**
 * Runs a cron job's prompt through the {@link AgentRuntime} in a fresh, ephemeral session keyed
 * {@code cron:{jobId}:{runId}}; the session is reset afterwards so runs never share history.
 * Usable directly as the {@code agentRunner} of a {@link io.jaiclaw.cron.CronJobExecutor}.
 */
public class AgentCronRunner implements CronAgentRunner {

    private static final Logger log = LoggerFactory.getLogger(AgentCronRunner.class);

    private final SessionManager sessionManager;
    private final AgentRuntime agentRuntime;
    private final ToolProfile defaultToolProfile;

    public AgentCronRunner(SessionManager sessionManager, AgentRuntime agentRuntime) {
        this(sessionManager, agentRuntime, ToolProfile.MINIMAL);
    }

    public AgentCronRunner(SessionManager sessionManager, AgentRuntime agentRuntime,
                           ToolProfile defaultToolProfile) {
        this.sessionManager = sessionManager;
        this.agentRuntime = agentRuntime;
        this.defaultToolProfile = defaultToolProfile != null ? defaultToolProfile : ToolProfile.MINIMAL;
    }

    @Override
    public String apply(CronJob job) {
        return run(job, UUID.randomUUID().toString(), defaultToolProfile);
    }

    /**
     * Runs {@code job.prompt()} with the given tool profile.
     *
     * @return the agent's response text
     */
    public String run(CronJob job, String runId, ToolProfile toolProfile) {
        String jobId = job.id();
        String agentId = job.agentId();
        String tenantId = job.tenantId();
        String sessionKey = "cron:" + jobId + ":" + runId;
        ToolProfile profile = toolProfile != null ? toolProfile : defaultToolProfile;

        log.info("Executing cron job '{}' (id={}, runId={}) with profile {}", job.name(), jobId, runId, profile);

        boolean tenantScoped = tenantId != null && !tenantId.isBlank();
        TenantContext previous = TenantContextHolder.get();
        if (tenantScoped) {
            TenantContextHolder.set(new DefaultTenantContext(tenantId, tenantId));
        }
        try {
            Session session = sessionManager.getOrCreate(sessionKey, agentId);
            AgentRuntimeContext context = new AgentRuntimeContext(
                    agentId, sessionKey, session, AgentIdentity.DEFAULT, profile, ".");
            AssistantMessage response = agentRuntime.run(job.prompt(), context).join();
            log.info("Cron job '{}' completed successfully", job.name());
            return response.content();
        } finally {
            sessionManager.reset(sessionKey);
            if (tenantScoped) {
                if (previous != null) TenantContextHolder.set(previous);
                else TenantContextHolder.clear();
            }
        }
    }
}
