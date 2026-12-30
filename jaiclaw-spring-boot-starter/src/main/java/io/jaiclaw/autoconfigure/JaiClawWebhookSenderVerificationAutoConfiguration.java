package io.jaiclaw.autoconfigure;

import io.jaiclaw.config.JaiClawProperties;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * {@link io.jaiclaw.gateway.webhook.sender.WebhookSenderVerifier} beans for the
 * built-in channels, consumed by {@code verifiedWebhookSenderProfiles} in
 * {@link JaiClawGatewayAutoConfiguration} (2.0.0).
 *
 * <p>Kept out of {@link JaiClawChannelAutoConfiguration} on purpose: the verifiers
 * are read from configuration and re-check the raw webhook request themselves,
 * so they need nothing from the channel adapters and the adapter wiring stays
 * untouched. A verifier is inert unless its channel is listed under
 * {@code jaiclaw.gateway.webhook.verified-sender-tool-profiles}.
 */
@AutoConfiguration
@AutoConfigureBefore(JaiClawGatewayAutoConfiguration.class)
@ConditionalOnClass(name = "io.jaiclaw.gateway.webhook.sender.WebhookSenderVerifier")
public class JaiClawWebhookSenderVerificationAutoConfiguration {

    /** Telegram: secret-token header + {@code allowed-users}, from {@code jaiclaw.channels.telegram.*}. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.jaiclaw.channel.telegram.TelegramAdapter")
    @ConditionalOnProperty(prefix = "jaiclaw.channels.telegram", name = "enabled", havingValue = "true")
    static class TelegramSenderVerification {

        @Bean
        @ConditionalOnMissingBean(TelegramWebhookSenderVerifier.class)
        public TelegramWebhookSenderVerifier telegramWebhookSenderVerifier(JaiClawProperties properties) {
            return new TelegramWebhookSenderVerifier(properties.channels().telegram());
        }
    }
}
