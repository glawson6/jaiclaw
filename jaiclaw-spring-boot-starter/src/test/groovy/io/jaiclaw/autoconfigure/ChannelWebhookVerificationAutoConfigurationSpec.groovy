package io.jaiclaw.autoconfigure

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.jaiclaw.channel.ChannelMessageHandler
import io.jaiclaw.channel.discord.DiscordAdapter
import io.jaiclaw.channel.line.LineAdapter
import io.jaiclaw.channel.slack.SlackAdapter
import io.jaiclaw.channel.telegram.TelegramAdapter
import io.jaiclaw.channel.telegram.TelegramHttpClient
import io.jaiclaw.channel.telegram.TelegramPollingStrategy
import io.jaiclaw.config.ChannelWebhookVerificationCheck
import io.jaiclaw.config.JaiClawProperties
import io.jaiclaw.gateway.WebhookDispatcher
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.ConfigurationPropertySource
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource
import org.springframework.http.ResponseEntity
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Instant
import java.util.HexFormat

/**
 * SEV-006 end to end through the starter's channel bean factories: properties
 * bound with the shipped defaults produce adapters that verify webhooks, a
 * webhook channel without its secret fails at bean creation, and polling
 * Telegram / Socket-Mode Slack / Gateway-mode Discord build without any webhook secret.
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

    private DiscordAdapter discord(JaiClawProperties props) {
        return new JaiClawChannelAutoConfiguration.DiscordAutoConfiguration().discordAdapter(props, dispatcher)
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

    // ── Discord ──

    private static final String DISCORD_INTERACTION =
            '{"type":2,"id":"i1","guild_id":"g1","channel_id":"c1","data":{"content":"hi"}}'

    private static KeyPair discordKeyPair() {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    }

    private static String rawPublicKeyHex(KeyPair keyPair) {
        byte[] encoded = keyPair.public.encoded
        byte[] raw = new byte[32]
        System.arraycopy(encoded, encoded.length - 32, raw, 0, 32)
        return HexFormat.of().formatHex(raw)
    }

    private static Map<String, String> discordSigned(KeyPair keyPair, String body) {
        String ts = String.valueOf(Instant.now().epochSecond)
        Signature signer = Signature.getInstance("Ed25519")
        signer.initSign(keyPair.private)
        signer.update(ts.getBytes(StandardCharsets.UTF_8))
        signer.update(body.getBytes(StandardCharsets.UTF_8))
        return ["x-signature-ed25519": HexFormat.of().formatHex(signer.sign()), "x-signature-timestamp": ts]
    }

    def "Interactions-mode Discord without a public key fails at bean creation"() {
        when:
        discord(bind([
                "jaiclaw.channels.discord.enabled"  : "true",
                "jaiclaw.channels.discord.bot-token": "discord-token",
        ]))

        then:
        IllegalStateException e = thrown()
        e.message.contains("jaiclaw.channels.discord.public-key")
    }

    def "Gateway-mode Discord without a public key builds"() {
        when:
        DiscordAdapter adapter = discord(bind([
                "jaiclaw.channels.discord.enabled"    : "true",
                "jaiclaw.channels.discord.bot-token"  : "discord-token",
                "jaiclaw.channels.discord.use-gateway": "true",
        ]))

        then:
        adapter != null
    }

    def "default-configured Interactions Discord rejects unsigned, forged and empty-header requests and accepts a signed one"() {
        given:
        KeyPair keyPair = discordKeyPair()
        DiscordAdapter adapter = discord(bind([
                "jaiclaw.channels.discord.enabled"   : "true",
                "jaiclaw.channels.discord.bot-token" : "discord-token",
                "jaiclaw.channels.discord.public-key": rawPublicKeyHex(keyPair),
        ]))
        adapter.start(handler)
        Map<String, String> signed = discordSigned(keyPair, DISCORD_INTERACTION)

        when:
        ResponseEntity<String> unsigned = dispatcher.dispatch("discord", DISCORD_INTERACTION, [:])
        ResponseEntity<String> forged = dispatcher.dispatch("discord", DISCORD_INTERACTION,
                ["x-signature-ed25519": "00" * 64, "x-signature-timestamp": signed["x-signature-timestamp"]])
        ResponseEntity<String> emptyHeader = dispatcher.dispatch("discord", DISCORD_INTERACTION,
                ["x-signature-ed25519": "", "x-signature-timestamp": signed["x-signature-timestamp"]])

        then:
        unsigned.statusCode.value() == 401
        forged.statusCode.value() == 401
        emptyHeader.statusCode.value() == 401
        0 * handler.onMessage(_)

        when:
        ResponseEntity<String> good = dispatcher.dispatch("discord", DISCORD_INTERACTION, signed)

        then:
        good.statusCode.value() == 200
        1 * handler.onMessage(_)

        cleanup:
        adapter.stop()
    }

    def "Interactions-mode Discord with verification explicitly off builds and logs a WARN"() {
        given:
        Logger checkLogger = (Logger) LoggerFactory.getLogger(ChannelWebhookVerificationCheck)
        ListAppender<ILoggingEvent> appender = new ListAppender<>()
        appender.start()
        checkLogger.addAppender(appender)

        when:
        DiscordAdapter adapter = discord(bind([
                "jaiclaw.channels.discord.enabled"         : "true",
                "jaiclaw.channels.discord.bot-token"       : "discord-token",
                "jaiclaw.channels.discord.verify-signature": "false",
        ]))

        then:
        adapter != null
        appender.list.any { ILoggingEvent event ->
            event.level == Level.WARN && event.formattedMessage.contains("jaiclaw.channels.discord.verify-signature=false")
        }

        cleanup:
        checkLogger.detachAppender(appender)
    }
}
