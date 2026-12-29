package io.jaiclaw.security;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/**
 * Security posture checks that apply to every application with
 * {@code jaiclaw-security} on the classpath — web or not.
 *
 * <p>Split out of {@link JaiClawSecurityAutoConfiguration} in 1.5.0, when that
 * class became servlet-only: the FIPS posture check is about the JVM and the
 * compliance profile, not about HTTP, and must keep running in non-web apps.
 */
@AutoConfiguration
public class JaiClawSecurityPostureAutoConfiguration {

    /**
     * Federal compliance (2026-08): always constructed but only enforces when
     * {@code jaiclaw.compliance.effective.fips-enforced=true} (default false).
     * Zero runtime cost when the compliance module is idle. Auto-enabled by
     * the {@code fips} or {@code fedramp-moderate} compliance profile;
     * opt-in individually via {@code jaiclaw.compliance.fips-enforced=true}.
     */
    @Bean
    @ConditionalOnMissingBean(FipsPostureStartupCheck.class)
    public FipsPostureStartupCheck fipsPostureStartupCheck(Environment env) {
        FipsPostureStartupCheck check = new FipsPostureStartupCheck(env);
        check.enforce();
        return check;
    }
}
