package io.jaiclaw.channel.macos;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;

/**
 * Registers the {@link MacOsNotificationChannelAdapter} bean when
 * {@code jaiclaw.channels.macos.enabled=true} and the JVM runs on macOS. The ChannelRegistry
 * auto-configuration collects every {@code ChannelAdapter} bean, so the channel is then
 * available as {@code macos}.
 */
@AutoConfiguration(beforeName = "io.jaiclaw.autoconfigure.JaiClawAgentAutoConfiguration")
@ConditionalOnProperty(prefix = "jaiclaw.channels.macos", name = "enabled", havingValue = "true")
@Conditional(OnMacOsCondition.class)
@EnableConfigurationProperties(MacOsNotificationProperties.class)
public class MacOsChannelAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public MacOsNotificationChannelAdapter macOsNotificationChannelAdapter(MacOsNotificationProperties properties) {
        return new MacOsNotificationChannelAdapter(properties);
    }
}
