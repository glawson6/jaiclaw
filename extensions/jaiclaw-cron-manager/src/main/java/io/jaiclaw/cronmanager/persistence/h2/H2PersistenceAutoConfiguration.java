package io.jaiclaw.cronmanager.persistence.h2;

import io.jaiclaw.core.tenant.TenantGuard;
import io.jaiclaw.cron.CronJobStore;
import io.jaiclaw.cron.autoconfigure.CronAutoConfiguration;
import io.jaiclaw.cronmanager.persistence.CronExecutionStore;
import io.jaiclaw.cronmanager.persistence.CronJobDefinitionStore;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * H2-specific persistence beans. Gated on property so alternative implementations
 * (MySQL, Redis, etc.) can replace this by declaring their own beans with a
 * different {@code havingValue}.
 * <p>
 * Runs before jaiclaw-cron's {@link CronAutoConfiguration}, so the H2-backed {@link CronJobStore}
 * replaces its JSON-file store.
 */
@AutoConfiguration(before = CronAutoConfiguration.class)
@ConditionalOnProperty(name = "jaiclaw.cron.persistence", havingValue = "h2", matchIfMissing = true)
class H2PersistenceAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    CronJobDefinitionStore cronJobDefinitionStore(JdbcTemplate jdbc, TenantGuard tenantGuard) {
        return new H2CronJobDefinitionStore(jdbc, tenantGuard);
    }

    @Bean
    @ConditionalOnMissingBean
    CronExecutionStore cronExecutionStore(JdbcTemplate jdbc, TenantGuard tenantGuard) {
        return new H2CronExecutionStore(jdbc, tenantGuard);
    }

    @Bean
    @ConditionalOnMissingBean(CronJobStore.class)
    CronJobStore h2CronJobStore(CronJobDefinitionStore definitionStore) {
        return new H2CronJobStore(definitionStore);
    }
}
