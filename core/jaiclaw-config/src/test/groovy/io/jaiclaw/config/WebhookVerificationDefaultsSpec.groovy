package io.jaiclaw.config

import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.ConfigurationPropertySource
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource
import spock.lang.Specification

/**
 * SEV-006: webhook verification is on by default for Telegram, Slack and LINE,
 * and a channel that receives webhooks with verification on but no secret fails
 * startup. Polling Telegram and Socket-Mode Slack need no webhook secret.
 */
class WebhookVerificationDefaultsSpec extends Specification {

    private static ChannelsProperties bind(Map<String, String> props) {
        List<ConfigurationPropertySource> sources = [new MapConfigurationPropertySource(props)]
        new Binder(sources)
                .bind("jaiclaw.channels", ChannelsProperties)
                .orElse(ChannelsProperties.DEFAULT)
    }

    // ── default-on binding ──

    def "verification defaults to true when each channel block is configured"() {
        when:
        ChannelsProperties channels = bind([
                "jaiclaw.channels.telegram.enabled"  : "true",
                "jaiclaw.channels.telegram.bot-token": "123:abc",
                "jaiclaw.channels.slack.enabled"     : "true",
                "jaiclaw.channels.slack.bot-token"   : "xoxb-1",
                "jaiclaw.channels.line.enabled"      : "true",
                "jaiclaw.channels.line.channel-secret": "s",
        ])

        then:
        channels.telegram().verifyWebhook()
        channels.slack().verifySignature()
        channels.line().verifySignature()
    }

    def "verification defaults to true when no channels are configured"() {
        when:
        ChannelsProperties channels = bind([:])

        then:
        channels.telegram().verifyWebhook()
        channels.slack().verifySignature()
        channels.line().verifySignature()

        and: "the programmatic defaults agree with the binder"
        ChannelsProperties.DEFAULT.telegram().verifyWebhook()
        ChannelsProperties.DEFAULT.slack().verifySignature()
        ChannelsProperties.DEFAULT.line().verifySignature()
        ChannelsProperties.TelegramProperties.builder().build().verifyWebhook()
        ChannelsProperties.SlackProperties.builder().build().verifySignature()
        ChannelsProperties.LineProperties.builder().build().verifySignature()
    }

    def "verification can still be turned off explicitly"() {
        when:
        ChannelsProperties channels = bind([
                "jaiclaw.channels.telegram.verify-webhook" : "false",
                "jaiclaw.channels.slack.verify-signature"  : "false",
                "jaiclaw.channels.line.verify-signature"   : "false",
        ])

        then:
        !channels.telegram().verifyWebhook()
        !channels.slack().verifySignature()
        !channels.line().verifySignature()
    }

    def "binding other telegram fields does not lose the existing defaults"() {
        when:
        ChannelsProperties channels = bind([
                "jaiclaw.channels.telegram.enabled"    : "true",
                "jaiclaw.channels.telegram.webhook-url": "https://example.test/webhook/telegram",
        ])

        then:
        channels.telegram().maskBotToken()
        channels.telegram().verifyWebhook()
        channels.telegram().webhookMode()
    }

    // ── startup check: Telegram ──

    def "enabled Telegram in webhook mode without a secret token fails startup, naming the property"() {
        given:
        ChannelsProperties channels = bind([
                "jaiclaw.channels.telegram.enabled"    : "true",
                "jaiclaw.channels.telegram.bot-token"  : "123:abc",
                "jaiclaw.channels.telegram.webhook-url": "https://example.test/webhook/telegram",
        ])

        when:
        ChannelWebhookVerificationCheck.requireTelegram(channels.telegram())

        then:
        IllegalStateException e = thrown()
        e.message.contains("jaiclaw.channels.telegram.webhook-secret-token")
    }

    def "enabled Telegram in webhook mode with a secret token starts"() {
        when:
        ChannelWebhookVerificationCheck.requireTelegram(bind([
                "jaiclaw.channels.telegram.enabled"             : "true",
                "jaiclaw.channels.telegram.webhook-url"         : "https://example.test/webhook/telegram",
                "jaiclaw.channels.telegram.webhook-secret-token": "s3cret",
        ]).telegram())

        then:
        noExceptionThrown()
    }

    def "polling Telegram without a secret token starts"() {
        when:
        ChannelWebhookVerificationCheck.requireTelegram(bind([
                "jaiclaw.channels.telegram.enabled"  : "true",
                "jaiclaw.channels.telegram.bot-token": "123:abc",
        ]).telegram())

        then:
        noExceptionThrown()
    }

    def "Telegram webhook mode with verification explicitly off starts (with a WARN)"() {
        when:
        ChannelWebhookVerificationCheck.requireTelegram(bind([
                "jaiclaw.channels.telegram.enabled"       : "true",
                "jaiclaw.channels.telegram.webhook-url"   : "https://example.test/webhook/telegram",
                "jaiclaw.channels.telegram.verify-webhook": "false",
        ]).telegram())

        then:
        noExceptionThrown()
    }

    def "disabled Telegram is never checked"() {
        when:
        ChannelWebhookVerificationCheck.requireTelegram(bind([
                "jaiclaw.channels.telegram.webhook-url": "https://example.test/webhook/telegram",
        ]).telegram())

        then:
        noExceptionThrown()
    }

    // ── startup check: Slack ──

    def "enabled Slack in Events API mode without a signing secret fails startup, naming the property"() {
        when:
        ChannelWebhookVerificationCheck.requireSlack(bind([
                "jaiclaw.channels.slack.enabled"  : "true",
                "jaiclaw.channels.slack.bot-token": "xoxb-1",
        ]).slack())

        then:
        IllegalStateException e = thrown()
        e.message.contains("jaiclaw.channels.slack.signing-secret")
    }

    def "Socket Mode Slack without a signing secret starts"() {
        when:
        ChannelWebhookVerificationCheck.requireSlack(bind([
                "jaiclaw.channels.slack.enabled"  : "true",
                "jaiclaw.channels.slack.bot-token": "xoxb-1",
                "jaiclaw.channels.slack.app-token": "xapp-1",
        ]).slack())

        then:
        noExceptionThrown()
    }

    def "Events API Slack with a signing secret starts"() {
        when:
        ChannelWebhookVerificationCheck.requireSlack(bind([
                "jaiclaw.channels.slack.enabled"       : "true",
                "jaiclaw.channels.slack.signing-secret": "abc",
        ]).slack())

        then:
        noExceptionThrown()
    }

    def "disabled Slack is never checked"() {
        when:
        ChannelWebhookVerificationCheck.requireSlack(bind([:]).slack())

        then:
        noExceptionThrown()
    }

    // ── startup check: LINE (webhook-only) ──

    def "enabled LINE without a channel secret fails startup, naming the property"() {
        when:
        ChannelWebhookVerificationCheck.requireLine(bind([
                "jaiclaw.channels.line.enabled"             : "true",
                "jaiclaw.channels.line.channel-access-token": "tok",
        ]).line())

        then:
        IllegalStateException e = thrown()
        e.message.contains("jaiclaw.channels.line.channel-secret")
    }

    def "enabled LINE with a channel secret starts"() {
        when:
        ChannelWebhookVerificationCheck.requireLine(bind([
                "jaiclaw.channels.line.enabled"       : "true",
                "jaiclaw.channels.line.channel-secret": "s",
        ]).line())

        then:
        noExceptionThrown()
    }

    def "LINE with verification explicitly off starts without a secret (with a WARN)"() {
        when:
        ChannelWebhookVerificationCheck.requireLine(bind([
                "jaiclaw.channels.line.enabled"         : "true",
                "jaiclaw.channels.line.verify-signature": "false",
        ]).line())

        then:
        noExceptionThrown()
    }
}
