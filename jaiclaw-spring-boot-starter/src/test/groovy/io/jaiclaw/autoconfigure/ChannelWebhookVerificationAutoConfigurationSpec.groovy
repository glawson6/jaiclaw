package io.jaiclaw.autoconfigure

import io.jaiclaw.channel.ChannelMessageHandler
import io.jaiclaw.channel.line.LineAdapter
import io.jaiclaw.channel.slack.SlackAdapter
import io.jaiclaw.channel.telegram.TelegramAdapter
import io.jaiclaw.channel.telegram.TelegramHttpClient
import io.jaiclaw.channel.telegram.TelegramPollingStrategy
import io.jaiclaw.config.JaiClawProperties
import io.jaiclaw.gateway.WebhookDispatcher
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.ConfigurationPropertySource
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource
import org.springframework.http.ResponseEntity
import spock.lang.Specification

/**
 * SEV-006 end to end through the starter's channel bean factories: properties
 * bound with the shipped defaults produce adapters that verify webhooks, a
 * webhook channel without its secret fails at bean creation, and polling
 * Telegram / Socket-Mode Slack build without any webhook secret.
 */
class ChannelWebhookVerificationAutoConfigurationSpec extends Specification {

    WebhookDispatcher dispatcher = new WebhookDispatcher()
    ChannelMessageHandler handler = Mock(ChannelMessageHandler)

    private static JaiClawProperties bind(Map<String, String> props) {
        List<ConfigurationPropertySource> sources = [new MapConfigurationPropertySource(props)]
        return new Binder(sources).bind("jaiclaw", JaiClawProperties).get()
    }

    private TelegramAdapter telegram(JaiClawProperties props) {
        return new JaiClawChannelAutoConfiguration.TelegramAutoConfiguration().telegramAdapter(
                props, dispatcher, Mock(TelegramHttpClient), Mock(TelegramPollingStrategy))
    }

    private SlackAdapter slack(JaiClawProperties props) {
        return new JaiClawChannelAutoConfiguration.SlackAutoConfiguration().slackAdapter(props, dispatcher)
    }

    private static LineAdapter line(JaiClawProperties props) {
        return new JaiClawChannelAutoConfiguration.LineAutoConfiguration().lineAdapter(props)
    }

    private static final String TELEGRAM_UPDATE =
            '{"update_id":1,"message":{"message_id":1,"from":{"id":5},"chat":{"id":5},"text":"hi"}}'
    private static final String SLACK_EVENT =
            '{"type":"event_callback","event":{"type":"message","user":"U1","channel":"C1","text":"hi"}}'

    // ── Telegram ──

    def "webhook-mode Telegram without a secret token fails at bean creation"() {
        when:
        telegram(bind([
                "jaiclaw.channels.telegram.enabled"    : "true",
                "jaiclaw.channels.telegram.bot-token"  : "123:abc",
                "jaiclaw.channels.telegram.webhook-url": "https://example.test/webhook/telegram",
        ]))

        then:
        IllegalStateException e = thrown()
        e.message.contains("jaiclaw.channels.telegram.webhook-secret-token")
    }

    def "polling Telegram without a secret token builds"() {
        when:
        TelegramAdapter adapter = telegram(bind([
                "jaiclaw.channels.telegram.enabled"  : "true",
                "jaiclaw.channels.telegram.bot-token": "123:abc",
        ]))

        then:
        adapter != null
    }

    def "default-configured webhook Telegram rejects a request without the secret-token header"() {
        given:
        TelegramAdapter adapter = telegram(bind([
                "jaiclaw.channels.telegram.enabled"             : "true",
                "jaiclaw.channels.telegram.bot-token"           : "123:abc",
                "jaiclaw.channels.telegram.webhook-url"         : "https://example.test/webhook/telegram",
                "jaiclaw.channels.telegram.webhook-secret-token": "s3cret",
        ]))
        adapter.start(handler)

        when:
        ResponseEntity<String> unsigned = dispatcher.dispatch("telegram", TELEGRAM_UPDATE, [:])
        ResponseEntity<String> forged = dispatcher.dispatch("telegram", TELEGRAM_UPDATE,
                ["x-telegram-bot-api-secret-token": "guess"])

        then:
        unsigned.statusCode.value() == 401
        forged.statusCode.value() == 401
        0 * handler.onMessage(_)

        cleanup:
        adapter.stop()
    }

    // ── Slack ──

    def "Events API Slack without a signing secret fails at bean creation"() {
        when:
        slack(bind([
                "jaiclaw.channels.slack.enabled"  : "true",
                "jaiclaw.channels.slack.bot-token": "xoxb-1",
        ]))

        then:
        IllegalStateException e = thrown()
        e.message.contains("jaiclaw.channels.slack.signing-secret")
    }

    def "Socket Mode Slack without a signing secret builds"() {
        when:
        SlackAdapter adapter = slack(bind([
                "jaiclaw.channels.slack.enabled"  : "true",
                "jaiclaw.channels.slack.bot-token": "xoxb-1",
                "jaiclaw.channels.slack.app-token": "xapp-1",
        ]))

        then:
        adapter != null
    }

    def "default-configured Events API Slack rejects an unsigned request"() {
        given:
        SlackAdapter adapter = slack(bind([
                "jaiclaw.channels.slack.enabled"       : "true",
                "jaiclaw.channels.slack.bot-token"     : "xoxb-1",
                "jaiclaw.channels.slack.signing-secret": "signing-secret",
        ]))
        adapter.start(handler)

        when:
        ResponseEntity<String> response = dispatcher.dispatch("slack", SLACK_EVENT, [:])

        then:
        response.statusCode.value() == 401
        0 * handler.onMessage(_)

        cleanup:
        adapter.stop()
    }

    // ── LINE ──

    def "enabled LINE without a channel secret fails at bean creation"() {
        when:
        line(bind([
                "jaiclaw.channels.line.enabled"             : "true",
                "jaiclaw.channels.line.channel-access-token": "tok",
        ]))

        then:
        IllegalStateException e = thrown()
        e.message.contains("jaiclaw.channels.line.channel-secret")
    }

    def "default-configured LINE refuses a request with no signature header"() {
        given:
        LineAdapter adapter = line(bind([
                "jaiclaw.channels.line.enabled"             : "true",
                "jaiclaw.channels.line.channel-access-token": "tok",
                "jaiclaw.channels.line.channel-secret"      : "secret",
        ]))
        adapter.start(handler)

        when:
        adapter.processWebhookPayload(
                '{"events":[{"type":"message","source":{"type":"user","userId":"U1"},' +
                        '"message":{"id":"m","type":"text","text":"hi"}}]}', null)

        then:
        0 * handler.onMessage(_)

        cleanup:
        adapter.stop()
    }
}
