package io.jaiclaw.cron.autoconfigure;

import io.jaiclaw.agent.AgentRuntime;
import io.jaiclaw.agent.session.SessionManager;
import io.jaiclaw.channel.ChannelRegistry;
import io.jaiclaw.core.ops.EmergencyStop;
import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.cron.CronAgentRunner;
import io.jaiclaw.cron.CronJobExecutor;
import io.jaiclaw.cron.CronJobStore;
import io.jaiclaw.cron.CronService;
import io.jaiclaw.cron.JsonFileCronJobStore;
import io.jaiclaw.cron.agent.AgentCronRunner;
import io.jaiclaw.cron.delivery.ChannelCronDeliveryHandler;
import io.jaiclaw.cron.delivery.CronDeliveryHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;
import java.util.List;

/**
 * Auto-configures a ready-to-use {@link CronService} whenever {@code jaiclaw-cron} is on the
 * classpath. Opt out with {@code jaiclaw.cron.enabled=false}.
 *
 * <p>Beans (each {@code @ConditionalOnMissingBean}, so apps and jaiclaw-cron-manager can
 * replace them — cron-manager's auto-configuration runs first so its H2 store and executor win):
 * <ul>
 *   <li>{@link CronJobStore} — {@link JsonFileCronJobStore} at {@code jaiclaw.cron.store-path}</li>
 *   <li>{@link CronAgentRunner} — {@link AgentCronRunner} when an {@link AgentRuntime} and a
 *       {@link SessionManager} exist</li>
 *   <li>{@link CronJobExecutor} — runs prompt jobs through the agent runner</li>
 *   <li>{@link ChannelCronDeliveryHandler} — when a {@link ChannelRegistry} exists</li>
 *   <li>{@link CronService} — wired with every {@link CronDeliveryHandler} bean, the optional
 *       {@link TenantGuard} and {@link EmergencyStop}</li>
 *   <li>{@link CronServiceLifecycle} — starts/stops the service with the context</li>
 * </ul>
 */
@AutoConfiguration(afterName = {
        "io.jaiclaw.autoconfigure.JaiClawTenantAutoConfiguration",
        "io.jaiclaw.autoconfigure.JaiClawAgentAutoConfiguration",
        "io.jaiclaw.autoconfigure.JaiClawGatewayAutoConfiguration",
        "io.jaiclaw.autoconfigure.JaiClawChannelAutoConfiguration"
})
@ConditionalOnProperty(name = "jaiclaw.cron.enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(CronProperties.class)
public class CronAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(CronAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    public CronJobStore cronJobStore(CronProperties properties, ObjectProvider<TenantGuard> tenantGuard) {
        return new JsonFileCronJobStore(Path.of(properties.storePath()), tenantGuard.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    public CronJobExecutor cronJobExecutor(ObjectProvider<CronAgentRunner> agentRunner) {
        CronAgentRunner runner = agentRunner.getIfAvailable();
        if (runner == null) {
            log.info("No AgentRuntime available — cron prompt jobs will fail; task jobs still run");
            return new CronJobExecutor(job -> {
                throw new IllegalStateException(
                        "No agent runtime is configured, so prompt job '" + job.name() + "' cannot run");
            });
        }
        return new CronJobExecutor(runner);
    }

    @Bean
    @ConditionalOnMissingBean
    public CronService cronService(CronJobStore cronJobStore,
                                   CronJobExecutor cronJobExecutor,
                                   CronProperties properties,
                                   ObjectProvider<TenantGuard> tenantGuard,
                                   ObjectProvider<EmergencyStop> emergencyStop,
                                   ObjectProvider<CronDeliveryHandler> deliveryHandlers) {
        return createCronService(cronJobStore, cronJobExecutor, properties,
                tenantGuard.getIfAvailable(), emergencyStop.getIfAvailable(),
                deliveryHandlers.orderedStream().toList());
    }

    /**
     * Builds a {@link CronService} from properties. Shared with jaiclaw-cron-manager so both
     * auto-configurations apply the same settings.
     */
    public static CronService createCronService(CronJobStore store, CronJobExecutor executor,
                                                CronProperties properties, TenantGuard tenantGuard,
                                                EmergencyStop emergencyStop,
                                                List<CronDeliveryHandler> deliveryHandlers) {
        CronProperties p = properties != null ? properties : CronProperties.defaults();
        CronService service = new CronService(store, executor, p.maxConcurrent(),
                (int) p.timeout().toSeconds(), tenantGuard, deliveryHandlers);
        service.setMissedRunGrace(p.missedRunGrace());
        service.setMaxHistory(p.maxHistory());
        // Optional: skip (and reschedule) due jobs while the operator has paused.
        service.setEmergencyStop(emergencyStop);
        return service;
    }

    @Bean
    @ConditionalOnMissingBean
    public CronServiceLifecycle cronServiceLifecycle(CronService cronService) {
        return new CronServiceLifecycle(cronService);
    }

    /** Agent-backed prompt runner — only when jaiclaw-agent is present. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.jaiclaw.agent.AgentRuntime")
    static class AgentRunnerConfiguration {

        @Bean
        @ConditionalOnMissingBean(CronAgentRunner.class)
        @ConditionalOnBean({AgentRuntime.class, SessionManager.class})
        public AgentCronRunner cronAgentRunner(SessionManager sessionManager, AgentRuntime agentRuntime,
                                               CronProperties properties) {
            return new AgentCronRunner(sessionManager, agentRuntime, properties.toolProfile());
        }
    }

    /** Channel delivery — only when jaiclaw-channel-api is present and a registry exists. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.jaiclaw.channel.ChannelRegistry")
    static class ChannelDeliveryConfiguration {

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnBean(ChannelRegistry.class)
        public ChannelCronDeliveryHandler channelCronDeliveryHandler(ChannelRegistry channelRegistry) {
            return new ChannelCronDeliveryHandler(channelRegistry);
        }
    }
}
