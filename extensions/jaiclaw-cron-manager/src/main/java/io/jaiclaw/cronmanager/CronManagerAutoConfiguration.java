package io.jaiclaw.cronmanager;

import io.jaiclaw.agent.AgentRuntime;
import io.jaiclaw.agent.session.SessionManager;
import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.cron.CronJobExecutor;
import io.jaiclaw.cron.CronJobStore;
import io.jaiclaw.cron.CronService;
import org.springframework.beans.factory.ObjectProvider;
import io.jaiclaw.cronmanager.agent.CronAgentFactory;
import io.jaiclaw.cronmanager.batch.CronBatchJobFactory;
import io.jaiclaw.cronmanager.mcp.CronManagerMcpToolProvider;
import io.jaiclaw.cronmanager.model.CronJobDefinition;
import io.jaiclaw.cronmanager.persistence.CronExecutionStore;
import io.jaiclaw.cronmanager.persistence.CronJobDefinitionStore;
import io.jaiclaw.cronmanager.policy.JobToolProfilePolicy;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Auto-configuration for the Cron Manager extension.
 * Activates only when {@code jaiclaw.cron.manager.enabled=true}.
 * <p>
 * Does NOT provide {@link io.jaiclaw.gateway.mcp.McpServerRegistry} or
 * {@link io.jaiclaw.gateway.mcp.McpController} — those are provided by the gateway's
 * auto-configuration (embedded mode) or the app's standalone configuration.
 */
@AutoConfiguration
@ConditionalOnProperty(name = "jaiclaw.cron.manager.enabled", havingValue = "true")
class CronManagerAutoConfiguration {

    @Bean
    CronAgentFactory cronAgentFactory(SessionManager sessionManager, AgentRuntime agentRuntime,
                                      ObjectProvider<JobToolProfilePolicy> profilePolicyProvider) {
        return new CronAgentFactory(sessionManager, agentRuntime, policy(profilePolicyProvider));
    }

    @Bean
    CronJobExecutor cronJobExecutor(CronJobDefinitionStore definitionStore,
                                    CronAgentFactory agentFactory) {
        return new CronJobExecutor(job -> {
            CronJobDefinition def = definitionStore.findById(job.id())
                    .orElse(new CronJobDefinition(job));
            return agentFactory.executeJob(def);
        });
    }

    @Bean
    CronService cronService(CronJobStore cronJobStore, CronJobExecutor cronJobExecutor,
                            TenantGuard tenantGuard,
                            ObjectProvider<io.jaiclaw.core.ops.EmergencyStop> emergencyStopProvider) {
        CronService service = new CronService(cronJobStore, cronJobExecutor, 5, 600, tenantGuard);
        // Optional: skip (and reschedule) due jobs while the operator has paused.
        service.setEmergencyStop(emergencyStopProvider.getIfAvailable());
        return service;
    }

    @Bean
    CronBatchJobFactory cronBatchJobFactory(JobRepository jobRepository,
                                            PlatformTransactionManager transactionManager,
                                            CronAgentFactory agentFactory,
                                            CronExecutionStore executionStore) {
        return new CronBatchJobFactory(jobRepository, transactionManager, agentFactory, executionStore);
    }

    @Bean
    CronJobManagerService cronJobManagerService(CronJobDefinitionStore definitionStore,
                                                CronExecutionStore executionStore,
                                                CronService cronService,
                                                CronBatchJobFactory batchJobFactory,
                                                JobLauncher jobLauncher,
                                                TenantGuard tenantGuard,
                                                ObjectProvider<JobToolProfilePolicy> profilePolicyProvider) {
        CronJobManagerService service = new CronJobManagerService(definitionStore, executionStore,
                cronService, batchJobFactory, jobLauncher, tenantGuard);
        service.setToolProfilePolicy(policy(profilePolicyProvider));
        return service;
    }

    @Bean
    CronManagerMcpToolProvider cronManagerMcpToolProvider(CronJobManagerService managerService,
                                                          ObjectProvider<JobToolProfilePolicy> profilePolicyProvider) {
        return new CronManagerMcpToolProvider(managerService, policy(profilePolicyProvider));
    }

    @Bean
    CronManagerLifecycle cronManagerLifecycle(CronJobManagerService managerService) {
        return new CronManagerLifecycle(managerService);
    }

    /**
     * The job tool-profile policy bean from {@code CronManagerToolProfilePolicyAutoConfiguration},
     * or the default policy (MESSAGING ceiling) when this configuration is used on its own.
     */
    private static JobToolProfilePolicy policy(ObjectProvider<JobToolProfilePolicy> provider) {
        return provider.getIfAvailable(JobToolProfilePolicy::defaults);
    }
}
