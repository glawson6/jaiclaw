package io.jaiclaw.cronmanager;

import io.jaiclaw.cronmanager.policy.JobToolProfilePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Binds {@link CronManagerProperties} and provides the {@link JobToolProfilePolicy} that caps
 * every cron job's tool profile (SEV-067). Kept apart from {@link CronManagerAutoConfiguration}
 * so the policy has one obvious home; that configuration injects the bean.
 */
@AutoConfiguration(before = CronManagerAutoConfiguration.class)
@ConditionalOnProperty(name = "jaiclaw.cron.manager.enabled", havingValue = "true")
@EnableConfigurationProperties(CronManagerProperties.class)
class CronManagerToolProfilePolicyAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(CronManagerToolProfilePolicyAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    JobToolProfilePolicy jobToolProfilePolicy(CronManagerProperties properties) {
        log.info("Cron job tool profiles are capped at {} ({})",
                properties.maxToolProfile(), JobToolProfilePolicy.CEILING_PROPERTY);
        return new JobToolProfilePolicy(properties.maxToolProfile());
    }
}
