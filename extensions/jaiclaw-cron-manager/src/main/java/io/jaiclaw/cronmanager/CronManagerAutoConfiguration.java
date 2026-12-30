package io.jaiclaw.cronmanager;

import io.jaiclaw.agent.AgentRuntime;
import io.jaiclaw.agent.session.SessionManager;
import io.jaiclaw.core.ops.EmergencyStop;
import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.cron.CronJobExecutor;
import io.jaiclaw.cron.CronJobStore;
import io.jaiclaw.cron.CronService;
import io.jaiclaw.cron.autoconfigure.CronAutoConfiguration;
import io.jaiclaw.cron.autoconfigure.CronProperties;
import io.jaiclaw.cron.delivery.CronDeliveryHandler;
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
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Auto-configuration for the Cron Manager extension.
 * Activates only when {@code jaiclaw.cron.manager.enabled=true}.
 * <p>
 * An opt-in layer over jaiclaw-cron's {@link CronAutoConfiguration}: it runs first, so its
 * H2-aware {@link CronJobExecutor} (per-job tool profile from the job definition) and
 * {@link CronService} take precedence. Every bean is {@code @ConditionalOnMissingBean}.
 * The service is built with the same {@code jaiclaw.cron.*} settings and receives every
 * {@link CronDeliveryHandler} bean.
 * <p>
 * Does NOT provide {@link io.jaiclaw.gateway.mcp.McpServerRegistry} or
 * {@link io.jaiclaw.gateway.mcp.McpController} — those are provided by the gateway's
 * auto-configuration (embedded mode) or the app's standalone configuration.
 */
@AutoConfiguration(before = CronAutoConfiguration.class)
@ConditionalOnProperty(name = "jaiclaw.cron.manager.enabled", havingValue = "true")
class CronManagerAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    CronAgentFactory cronAgentFactory(SessionManager sessionManager, AgentRuntime agentRuntime,
                                      ObjectProvider<JobToolProfilePolicy> profilePolicyProvider) {
        return new CronAgentFactory(sessionManager, agentRuntime, policy(profilePolicyProvider));
    }

    @Bean
    @ConditionalOnMissingBean
    CronJobExecutor cronJobExecutor(CronJobDefinitionStore definitionStore,
                                    CronAgentFactory agentFactory) {
        return new CronJobExecutor(job -> {
            CronJobDefinition def = definitionStore.findById(job.id())
                    .orElse(new CronJobDefinition(job));
            return agentFactory.executeJob(def);
        });
    }

    @Bean
    @ConditionalOnMissingBean
    CronService cronService(CronJobStore cronJobStore, CronJobExecutor cronJobExecutor,
                            TenantGuard tenantGuard,
                            ObjectProvider<CronProperties> cronProperties,
                            ObjectProvider<EmergencyStop> emergencyStopProvider,
                            ObjectProvider<CronDeliveryHandler> deliveryHandlers) {
        return CronAutoConfiguration.createCronService(cronJobStore, cronJobExecutor,
                cronProperties.getIfAvailable(), tenantGuard, emergencyStopProvider.getIfAvailable(),
                deliveryHandlers.orderedStream().toList());
    }

    @Bean
    @ConditionalOnMissingBean
    CronBatchJobFactory cronBatchJobFactory(JobRepository jobRepository,
                                            PlatformTransactionManager transactionManager,
                                            CronAgentFactory agentFactory,
                                            CronExecutionStore executionStore) {
        return new CronBatchJobFactory(jobRepository, transactionManager, agentFactory, executionStore);
    }

    @Bean
    @ConditionalOnMissingBean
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
    @ConditionalOnMissingBean
    CronManagerMcpToolProvider cronManagerMcpToolProvider(CronJobManagerService managerService,
                                                          ObjectProvider<JobToolProfilePolicy> profilePolicyProvider) {
        return new CronManagerMcpToolProvider(managerService, policy(profilePolicyProvider));
    }

    @Bean
    @ConditionalOnMissingBean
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
