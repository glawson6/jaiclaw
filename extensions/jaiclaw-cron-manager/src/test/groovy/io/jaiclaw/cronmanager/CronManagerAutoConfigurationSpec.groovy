package io.jaiclaw.cronmanager

import io.jaiclaw.agent.AgentRuntime
import io.jaiclaw.agent.session.SessionManager
import io.jaiclaw.core.tenant.TenantGuard
import io.jaiclaw.core.tenant.TenantProperties
import io.jaiclaw.cron.CronJobExecutor
import io.jaiclaw.cron.CronJobStore
import io.jaiclaw.cron.CronService
import io.jaiclaw.cron.autoconfigure.CronAutoConfiguration
import io.jaiclaw.cronmanager.persistence.h2.H2CronJobStore
import io.jaiclaw.cronmanager.persistence.h2.H2PersistenceAutoConfiguration
import org.springframework.batch.core.launch.JobLauncher
import org.springframework.batch.core.repository.JobRepository
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType
import org.springframework.transaction.PlatformTransactionManager
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path

/**
 * jaiclaw-cron's CronAutoConfiguration and cron-manager's auto-configurations together:
 * the manager's H2 store, executor and service win; exactly one of each exists.
 */
class CronManagerAutoConfigurationSpec extends Specification {

    @TempDir
    Path tempDir

    ApplicationContextRunner runner() {
        def ds = new EmbeddedDatabaseBuilder().setType(EmbeddedDatabaseType.H2).generateUniqueName(true)
                .addScript("classpath:schema.sql").build()
        AgentRuntime agentRuntime = Stub()
        SessionManager sessionManager = Stub()
        JobRepository jobRepository = Stub()
        PlatformTransactionManager txManager = Stub()
        JobLauncher jobLauncher = Stub()
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(CronAutoConfiguration, CronManagerAutoConfiguration,
                        H2PersistenceAutoConfiguration))
                .withPropertyValues("jaiclaw.cron.store-path=" + tempDir.resolve("jobs.json"))
                .withBean(JdbcTemplate, { new JdbcTemplate(ds) })
                .withBean(TenantGuard, { new TenantGuard(TenantProperties.DEFAULT) })
                .withBean(AgentRuntime, { agentRuntime })
                .withBean(SessionManager, { sessionManager })
                .withBean(JobRepository, { jobRepository })
                .withBean(PlatformTransactionManager, { txManager })
                .withBean(JobLauncher, { jobLauncher })
    }

    def "with the manager enabled its H2 store and service are used"() {
        expect:
        runner().withPropertyValues("jaiclaw.cron.manager.enabled=true").run { ctx ->
            assert ctx.getStartupFailure() == null
            assert ctx.getBeansOfType(CronJobStore).size() == 1
            assert ctx.getBean(CronJobStore) instanceof H2CronJobStore
            assert ctx.getBeansOfType(CronService).size() == 1
            assert ctx.getBeansOfType(CronJobExecutor).size() == 1
            assert ctx.getBeansOfType(CronJobManagerService).size() == 1
            assert ctx.getBean(CronService).isStarted()
        }
    }

    def "with the manager disabled, jaiclaw-cron still provides a CronService"() {
        expect:
        runner().run { ctx ->
            assert ctx.getStartupFailure() == null
            assert ctx.getBeansOfType(CronService).size() == 1
            assert ctx.getBeansOfType(CronJobManagerService).isEmpty()
        }
    }
}
