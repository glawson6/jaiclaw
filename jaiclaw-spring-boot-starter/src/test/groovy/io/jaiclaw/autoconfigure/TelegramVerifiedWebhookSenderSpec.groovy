package io.jaiclaw.autoconfigure

import io.jaiclaw.agent.AgentRuntime
import io.jaiclaw.agent.AgentRuntimeContext
import io.jaiclaw.agent.session.SessionManager
import io.jaiclaw.channel.ChannelMessage
import io.jaiclaw.channel.ChannelRegistry
import io.jaiclaw.channel.telegram.TelegramAdapter
import io.jaiclaw.channel.telegram.TelegramHttpClient
import io.jaiclaw.channel.telegram.TelegramPollingStrategy
import io.jaiclaw.config.JaiClawProperties
import io.jaiclaw.core.model.AssistantMessage
import io.jaiclaw.core.model.Session
import io.jaiclaw.core.tool.ToolProfile
import io.jaiclaw.core.tool.ToolProfileHolder
import io.jaiclaw.gateway.GatewayController
import io.jaiclaw.gateway.GatewayService
import io.jaiclaw.gateway.WebhookDispatcher
import io.jaiclaw.gateway.webhook.sender.InboundWebhook
import io.jaiclaw.gateway.webhook.sender.InboundWebhookContext
import io.jaiclaw.gateway.webhook.sender.VerifiedWebhookSenderProfiles
import io.jaiclaw.gateway.webhook.sender.WebhookSenderProfileProperties
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.ConfigurationPropertySource
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource
import org.springframework.http.ResponseEntity
import spock.lang.Specification
import spock.lang.Unroll

import java.util.concurrent.CompletableFuture

/**
 * Option B for Telegram, end to end with the real {@link TelegramAdapter} built by
 * the starter's factory: {@code POST /webhook/telegram} → {@link GatewayController}
 * → adapter secret-token check + allow-list → {@link GatewayService} → the
 * {@link AgentRuntimeContext}. Eligibility comes from {@link TelegramWebhookSenderVerifier},
 * which re-checks the secret header and {@code sender_id} itself.
 */
class TelegramVerifiedWebhookSenderSpec extends Specification {

    static final String SECRET = "tg-secret"
    static final String HEADER = "x-telegram-bot-api-secret-token"

    static final Map<String, String> WEBHOOK_MODE = [
            "jaiclaw.channels.telegram.enabled"             : "true",
            "jaiclaw.channels.telegram.bot-token"           : "123:abc",
            "jaiclaw.channels.telegram.webhook-url"         : "https://example.test/webhook/telegram",
            "jaiclaw.channels.telegram.webhook-secret-token": SECRET,
            "jaiclaw.channels.telegram.allowed-users"       : "111, 333",
    ]

    AgentRuntime agentRuntime = Mock()
    SessionManager sessionManager = Mock() {
        getOrCreate(_, _) >> { String key, String agent -> Session.create("s1", key, agent) }
    }
    List<ToolProfile> seen = []

    def setup() {
        agentRuntime.run(_ as String, _ as List, _ as AgentRuntimeContext) >> { String in, List media, AgentRuntimeContext ctx ->
            seen << ctx.toolProfile()
            return CompletableFuture.completedFuture(AssistantMessage.builder().id("r").content("ok").build())
        }
    }

    def cleanup() {
        ToolProfileHolder.clear()
    }

    private static JaiClawProperties bind(Map<String, String> props) {
        List<ConfigurationPropertySource> sources = [new MapConfigurationPropertySource(props)]
        return new Binder(sources).bind("jaiclaw", JaiClawProperties).get()
    }

    private static WebhookSenderProfileProperties senderProps(Map<String, String> props) {
        List<ConfigurationPropertySource> sources = [new MapConfigurationPropertySource(props)]
        return new Binder(sources).bind("jaiclaw.gateway.webhook", WebhookSenderProfileProperties)
                .orElse(WebhookSenderProfileProperties.defaults())
    }

    /** Wires adapter + gateway + controller the way the starter does. */
    private GatewayController wire(Map<String, String> telegramProps, Map<String, String> senderProfileProps) {
        JaiClawProperties props = bind(telegramProps)
        WebhookDispatcher dispatcher = new WebhookDispatcher()
        TelegramAdapter adapter = new JaiClawChannelAutoConfiguration.TelegramAutoConfiguration().telegramAdapter(
                props, dispatcher, Mock(TelegramHttpClient), Mock(TelegramPollingStrategy))
        ChannelRegistry registry = new ChannelRegistry()
        registry.register(adapter)
        TelegramWebhookSenderVerifier verifier =
                new JaiClawWebhookSenderVerificationAutoConfiguration.TelegramSenderVerification()
                        .telegramWebhookSenderVerifier(props)
        GatewayService gateway = GatewayService.builder()
                .agentRuntime(agentRuntime)
                .sessionManager(sessionManager)
                .channelRegistry(registry)
                .defaultAgentId("default")
                .defaultToolProfile(ToolProfile.MINIMAL)
                .verifiedWebhookSenderProfiles(VerifiedWebhookSenderProfiles.create(
                        senderProps(senderProfileProps), registry, [verifier]))
                .build()
        gateway.start()
        return new GatewayController(gateway, dispatcher)
    }

    private static String update(long fromId, String text) {
        return """{"update_id":7,"message":{"message_id":9,"from":{"id":${fromId}},""" +
                """"chat":{"id":-100${fromId}},"text":"${text}"}}"""
    }

    def "property binds case-insensitively and defaults to nothing configured"() {
        expect:
        senderProps([:]).verifiedSenderToolProfiles().isEmpty()
        !senderProps([:]).allowPrivilegedVerifiedSenderProfiles()
        senderProps(["jaiclaw.gateway.webhook.verified-sender-tool-profiles.telegram": "messaging"])
                .verifiedSenderToolProfiles() == [telegram: ToolProfile.MESSAGING]
    }

    def "unset: an allow-listed Telegram webhook sender keeps WEBHOOK_SAFE (unchanged behaviour)"() {
        given:
        GatewayController c = wire(WEBHOOK_MODE, [:])

        when:
        ResponseEntity<String> r = c.webhook("telegram", update(111, "done 42"), [(HEADER): SECRET])

        then:
        r.statusCode.value() == 200
        seen == [ToolProfile.WEBHOOK_SAFE]
    }

    def "configured: a verified, allow-listed Telegram sender runs with MESSAGING"() {
        given:
        GatewayController c = wire(WEBHOOK_MODE,
                ["jaiclaw.gateway.webhook.verified-sender-tool-profiles.telegram": "MESSAGING"])

        when:
        c.webhook("telegram", update(111, "done 42"), [(HEADER): SECRET])
        c.webhook("telegram", update(333, "snooze 42 1h"), [(HEADER): SECRET])

        then:
        seen == [ToolProfile.MESSAGING, ToolProfile.MESSAGING]

        and: "nothing leaks onto the thread"
        ToolProfileHolder.get() == null
        InboundWebhookContext.current().isEmpty()
    }

    def "configured: a sender not on allowed-users is dropped by the adapter, as today"() {
        given:
        GatewayController c = wire(WEBHOOK_MODE,
                ["jaiclaw.gateway.webhook.verified-sender-tool-profiles.telegram": "MESSAGING"])

        when:
        ResponseEntity<String> r = c.webhook("telegram", update(999, "done 42"), [(HEADER): SECRET])

        then:
        r.statusCode.value() == 200
        seen.isEmpty()
    }

    @Unroll
    def "configured: secret token '#token' is rejected with 401 and never reaches the agent"() {
        given:
        GatewayController c = wire(WEBHOOK_MODE,
                ["jaiclaw.gateway.webhook.verified-sender-tool-profiles.telegram": "MESSAGING"])

        when:
        ResponseEntity<String> r = c.webhook("telegram", update(111, "done 42"),
                token == null ? [:] : [(HEADER): token])

        then:
        r.statusCode.value() == 401
        seen.isEmpty()

        where:
        token << ["wrong", "", null]
    }

    def "the verifier re-checks independently: a wrong header or unknown sender is never vouched for"() {
        given:
        TelegramWebhookSenderVerifier v = new TelegramWebhookSenderVerifier(bind(WEBHOOK_MODE).channels().telegram())
        ChannelMessage alice = ChannelMessage.inbound("1", "telegram", "a", "c", "x", [sender_id: "111"])
        ChannelMessage eve = ChannelMessage.inbound("1", "telegram", "a", "c", "x", [sender_id: "999"])
        ChannelMessage noSender = ChannelMessage.inbound("1", "telegram", "a", "c", "x", [:])

        expect:
        v.unmetPreconditions().isEmpty()
        v.isVerifiedAllowListedSender(new InboundWebhook("telegram", ["X-Telegram-Bot-Api-Secret-Token": SECRET], "", null), alice)
        !v.isVerifiedAllowListedSender(new InboundWebhook("telegram", [(HEADER): "nope"], "", null), alice)
        !v.isVerifiedAllowListedSender(new InboundWebhook("telegram", [:], "", null), alice)
        !v.isVerifiedAllowListedSender(new InboundWebhook("telegram", [(HEADER): SECRET], "", null), eve)
        !v.isVerifiedAllowListedSender(new InboundWebhook("telegram", [(HEADER): SECRET], "", null), noSender)
        !v.isVerifiedAllowListedSender(new InboundWebhook("slack", [(HEADER): SECRET], "", null), alice)
    }

    @Unroll
    def "startup fails when Telegram #why"() {
        when:
        wire(WEBHOOK_MODE + overrides, ["jaiclaw.gateway.webhook.verified-sender-tool-profiles.telegram": "MESSAGING"])

        then:
        IllegalStateException e = thrown()
        e.message.contains("jaiclaw.gateway.webhook.verified-sender-tool-profiles.telegram")
        e.message.contains(expected)

        where:
        why                         | overrides                                              || expected
        "has verification disabled" | ["jaiclaw.channels.telegram.verify-webhook": "false"]  || "jaiclaw.channels.telegram.verify-webhook is false"
        "has no allow-list"         | ["jaiclaw.channels.telegram.allowed-users": ""]        || "jaiclaw.channels.telegram.allowed-users is empty"
        "is in long-polling mode"   | ["jaiclaw.channels.telegram.webhook-url": ""]          || "jaiclaw.channels.telegram.webhook-url is not set"
    }

    def "startup fails for FULL without the privileged flag"() {
        when:
        wire(WEBHOOK_MODE, ["jaiclaw.gateway.webhook.verified-sender-tool-profiles.telegram": "FULL"])

        then:
        IllegalStateException e = thrown()
        e.message.contains("allow-privileged-verified-sender-profiles")
    }

    def "FULL with the privileged flag is accepted and applied"() {
        given:
        GatewayController c = wire(WEBHOOK_MODE, [
                "jaiclaw.gateway.webhook.verified-sender-tool-profiles.telegram": "FULL",
                "jaiclaw.gateway.webhook.allow-privileged-verified-sender-profiles": "true"])

        when:
        c.webhook("telegram", update(111, "hi"), [(HEADER): SECRET])

        then:
        seen == [ToolProfile.FULL]
    }

    def "startup fails for a channel that is configured but not registered"() {
        when:
        wire(WEBHOOK_MODE, ["jaiclaw.gateway.webhook.verified-sender-tool-profiles.slack": "MESSAGING"])

        then:
        IllegalStateException e = thrown()
        e.message.contains("jaiclaw.gateway.webhook.verified-sender-tool-profiles.slack")
        e.message.contains("not registered")
    }
}
