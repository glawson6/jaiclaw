package io.jaiclaw.gateway.webhook.sender

import io.jaiclaw.agent.AgentRuntime
import io.jaiclaw.agent.AgentRuntimeContext
import io.jaiclaw.agent.session.SessionManager
import io.jaiclaw.channel.AbstractChannelAdapter
import io.jaiclaw.channel.ChannelMessage
import io.jaiclaw.channel.ChannelRegistry
import io.jaiclaw.channel.DeliveryResult
import io.jaiclaw.channel.chunking.PlatformLimits
import io.jaiclaw.channel.util.WebhookSignatureUtil
import io.jaiclaw.core.model.AssistantMessage
import io.jaiclaw.core.model.Session
import io.jaiclaw.core.tool.ToolProfile
import io.jaiclaw.core.tool.ToolProfileHolder
import io.jaiclaw.gateway.GatewayController
import io.jaiclaw.gateway.GatewayService
import io.jaiclaw.gateway.WebhookDispatcher
import org.springframework.http.ResponseEntity
import spock.lang.Specification
import spock.lang.Unroll

import java.util.concurrent.CompletableFuture

/**
 * Option B end to end: {@code POST /webhook/{channelId}} → {@link GatewayController}
 * (WEBHOOK_SAFE clamp) → a stub adapter that verifies a secret header and an
 * allow-list → {@link GatewayService#onMessage} → the {@link AgentRuntimeContext}
 * handed to {@link AgentRuntime}.
 */
class VerifiedWebhookSenderGatewaySpec extends Specification {

    static final String SECRET = "s3cret"

    AgentRuntime agentRuntime = Mock()
    SessionManager sessionManager = Mock() {
        getOrCreate(_, _) >> { String key, String agent -> Session.create("s1", key, agent) }
    }
    ChannelRegistry registry = new ChannelRegistry()
    WebhookDispatcher dispatcher = new WebhookDispatcher()
    StubAdapter adapter = new StubAdapter(dispatcher, SECRET, ["alice"] as Set)
    List<ToolProfile> seen = []

    def setup() {
        registry.register(adapter)
        agentRuntime.run(_ as String, _ as List, _ as AgentRuntimeContext) >> { String in, List media, AgentRuntimeContext ctx ->
            seen << ctx.toolProfile()
            return CompletableFuture.completedFuture(AssistantMessage.builder().id("r").content("ok").build())
        }
    }

    def cleanup() {
        ToolProfileHolder.clear()
    }

    private GatewayController controller(Map<String, ToolProfile> profiles, boolean allowPrivileged = false) {
        GatewayService gateway = GatewayService.builder()
                .agentRuntime(agentRuntime)
                .sessionManager(sessionManager)
                .channelRegistry(registry)
                .defaultAgentId("default")
                .defaultToolProfile(ToolProfile.MINIMAL)
                .verifiedWebhookSenderProfiles(VerifiedWebhookSenderProfiles.create(
                        new WebhookSenderProfileProperties(profiles, allowPrivileged), registry, []))
                .build()
        gateway.start()
        return new GatewayController(gateway, dispatcher)
    }

    private static Map<String, String> sig(String value) {
        return value == null ? [:] : ["x-stub-signature": value]
    }

    def "unset: a verified, allow-listed webhook sender still gets WEBHOOK_SAFE"() {
        given:
        GatewayController c = controller([:])

        when:
        ResponseEntity<String> r = c.webhook("stub", "alice:done 42", sig(SECRET))

        then:
        r.statusCode.value() == 200
        seen == [ToolProfile.WEBHOOK_SAFE]
    }

    def "configured: a verified, allow-listed webhook sender's profile reaches the AgentRuntimeContext"() {
        given:
        GatewayController c = controller([stub: ToolProfile.MESSAGING])

        when:
        c.webhook("stub", "alice:snooze 42 1h", sig(SECRET))

        then:
        seen == [ToolProfile.MESSAGING]
    }

    @Unroll
    def "configured: #why → #outcome"() {
        given:
        GatewayController c = controller([stub: ToolProfile.MESSAGING])
        adapter.verifierAgrees = verifierAgrees

        when:
        ResponseEntity<String> r = c.webhook("stub", body, sig(header))

        then:
        r.statusCode.value() == status
        seen == expected

        where:
        why                                            | body          | header  | verifierAgrees || status | expected                   | outcome
        "sender not on the allow-list (adapter drops)" | "mallory:hi"  | SECRET  | true           || 200    | []                         | "rejected as today"
        "signature verification failed"                | "alice:hi"    | "wrong" | true           || 401    | []                         | "rejected as today"
        "no signature at all"                          | "alice:hi"    | null    | true           || 401    | []                         | "rejected as today"
        "adapter accepted but the verifier disagrees"  | "alice:hi"    | SECRET  | false          || 200    | [ToolProfile.WEBHOOK_SAFE] | "WEBHOOK_SAFE"
    }

    def "an adapter with an open allow-list lets anyone in, and they keep WEBHOOK_SAFE"() {
        given: "the adapter accepts every sender, but the verifier only vouches for alice"
        adapter.adapterAllowsAll = true
        GatewayController c = controller([stub: ToolProfile.MESSAGING])

        when:
        c.webhook("stub", "mallory:hi", sig(SECRET))
        c.webhook("stub", "alice:hi", sig(SECRET))

        then:
        seen == [ToolProfile.WEBHOOK_SAFE, ToolProfile.MESSAGING]
    }

    def "a message that did not come through the webhook path is never elevated"() {
        given:
        controller([stub: ToolProfile.MESSAGING])

        when: "the adapter pushes a polled message directly"
        adapter.push("alice", "hi")

        then:
        seen == [ToolProfile.MINIMAL]
    }

    def "an authenticated caller's own narrower profile still caps the elevation"() {
        given:
        GatewayController c = controller([stub: ToolProfile.MESSAGING])
        ToolProfileHolder.set(ToolProfile.MINIMAL)

        when:
        c.webhook("stub", "alice:hi", sig(SECRET))

        then:
        seen == [ToolProfile.MINIMAL]
        ToolProfileHolder.get() == ToolProfile.MINIMAL
    }

    def "nothing leaks onto the thread after the webhook returns"() {
        given:
        GatewayController c = controller([stub: ToolProfile.MESSAGING])

        when:
        c.webhook("stub", "alice:hi", sig(SECRET))
        adapter.push("alice", "polled after")

        then:
        seen == [ToolProfile.MESSAGING, ToolProfile.MINIMAL]
        ToolProfileHolder.get() == null
        InboundWebhookContext.current().isEmpty()
    }

    def "the context is cleared even when the dispatch throws"() {
        when:
        InboundWebhookContext.within(new InboundWebhook("stub", [:], "", null), { throw new IllegalStateException("x") })

        then:
        thrown(IllegalStateException)
        InboundWebhookContext.current().isEmpty()
    }

    // --- startup validation -------------------------------------------------

    @Unroll
    def "startup refuses #profile without the privileged flag, accepts it with the flag"() {
        when:
        VerifiedWebhookSenderProfiles.create(
                new WebhookSenderProfileProperties([stub: profile], false), registry, [])

        then:
        IllegalStateException e = thrown()
        e.message.contains("jaiclaw.gateway.webhook.verified-sender-tool-profiles.stub=" + profile)
        e.message.contains("jaiclaw.gateway.webhook.allow-privileged-verified-sender-profiles")

        when:
        VerifiedWebhookSenderProfiles ok = VerifiedWebhookSenderProfiles.create(
                new WebhookSenderProfileProperties([stub: profile], true), registry, [])

        then:
        ok.profiles() == [stub: profile]

        where:
        profile << [ToolProfile.FULL, ToolProfile.CODING]
    }

    @Unroll
    def "startup refuses #profile, which is not above WEBHOOK_SAFE"() {
        when:
        VerifiedWebhookSenderProfiles.create(new WebhookSenderProfileProperties([stub: profile], false), registry, [])

        then:
        IllegalStateException e = thrown()
        e.message.contains("not above WEBHOOK_SAFE")

        where:
        profile << [ToolProfile.NONE, ToolProfile.MINIMAL, ToolProfile.WEBHOOK_SAFE]
    }

    def "startup fails for a channel that is not registered"() {
        when:
        VerifiedWebhookSenderProfiles.create(
                new WebhookSenderProfileProperties([nope: ToolProfile.MESSAGING], false), registry, [])

        then:
        IllegalStateException e = thrown()
        e.message.contains("jaiclaw.gateway.webhook.verified-sender-tool-profiles.nope")
        e.message.contains("not registered")
    }

    def "startup fails for a registered channel with no verifier"() {
        given:
        ChannelRegistry plain = new ChannelRegistry()
        plain.register(new PlainAdapter())

        when:
        VerifiedWebhookSenderProfiles.create(
                new WebhookSenderProfileProperties([plain: ToolProfile.MESSAGING], false), plain, [])

        then:
        IllegalStateException e = thrown()
        e.message.contains("cannot verify its webhook senders")
    }

    @Unroll
    def "startup fails when the channel reports: #missing"() {
        given:
        adapter.unmet = [missing]

        when:
        VerifiedWebhookSenderProfiles.create(
                new WebhookSenderProfileProperties([stub: ToolProfile.MESSAGING], false), registry, [])

        then:
        IllegalStateException e = thrown()
        e.message.contains("jaiclaw.gateway.webhook.verified-sender-tool-profiles.stub: " + missing)

        where:
        missing << ["stub.verify is false (verification disabled)", "stub.allowed-users is empty (no sender allow-list)"]
    }

    def "a separately registered verifier bean is used when the adapter is not one"() {
        given:
        ChannelRegistry plain = new ChannelRegistry()
        plain.register(new PlainAdapter())
        WebhookSenderVerifier bean = Mock() {
            channelId() >> "plain"
            unmetPreconditions() >> []
        }

        expect:
        VerifiedWebhookSenderProfiles.create(
                new WebhookSenderProfileProperties([plain: ToolProfile.MESSAGING], false), plain, [bean])
                .profiles() == [plain: ToolProfile.MESSAGING]
    }

    def "defaults() and an empty map build a policy that never elevates"() {
        expect:
        !WebhookSenderProfileProperties.defaults().isConfigured()
        VerifiedWebhookSenderProfiles.create(WebhookSenderProfileProperties.defaults(), null, null)
                .resolve(ChannelMessage.inbound("1", "stub", "a", "p", "x", [:]), ToolProfile.WEBHOOK_SAFE) ==
                ToolProfile.WEBHOOK_SAFE
    }

    // --- stubs ----------------------------------------------------------------

    /**
     * Verifies {@code x-stub-signature} and an allow-list in its webhook handler,
     * dispatching accepted messages synchronously (as every built-in adapter does),
     * and is its own {@link WebhookSenderVerifier}. Body format: {@code sender:text}.
     */
    static class StubAdapter extends AbstractChannelAdapter implements WebhookSenderVerifier {
        final WebhookDispatcher dispatcher
        final String secret
        final Set<String> allowed
        boolean adapterAllowsAll = false
        boolean verifierAgrees = true
        List<String> unmet = []

        StubAdapter(WebhookDispatcher dispatcher, String secret, Set<String> allowed) {
            super("stub", "Stub", PlatformLimits.DEFAULT)
            this.dispatcher = dispatcher
            this.secret = secret
            this.allowed = allowed
        }

        @Override
        protected void doStart() {
            dispatcher.register("stub", { String body, Map<String, String> headers ->
                if (!WebhookSignatureUtil.constantTimeEquals(headers.get("x-stub-signature"), secret)) {
                    return ResponseEntity.status(401).body("bad signature")
                }
                String[] parts = body.split(":", 2)
                if (adapterAllowsAll || allowed.contains(parts[0])) {
                    dispatchInbound(message(parts[0], parts[1]))
                }
                return ResponseEntity.ok("ok")
            } as WebhookDispatcher.WebhookHandler)
        }

        void push(String sender, String text) {
            dispatchInbound(message(sender, text))
        }

        private static ChannelMessage message(String sender, String text) {
            return ChannelMessage.inbound(UUID.randomUUID().toString(), "stub", "acct", "chat-1", text,
                    [sender_id: sender])
        }

        @Override protected void doStop() {}

        @Override protected DeliveryResult doSend(ChannelMessage message) { new DeliveryResult.Success("x") }

        @Override List<String> unmetPreconditions() { unmet }

        @Override
        boolean isVerifiedAllowListedSender(InboundWebhook webhook, ChannelMessage message) {
            return verifierAgrees &&
                    WebhookSignatureUtil.constantTimeEquals(webhook.header("X-Stub-Signature"), secret) &&
                    allowed.contains(message.platformData().get("sender_id"))
        }
    }

    static class PlainAdapter extends AbstractChannelAdapter {
        PlainAdapter() { super("plain", "Plain", PlatformLimits.DEFAULT) }
        @Override protected void doStart() {}
        @Override protected void doStop() {}
        @Override protected DeliveryResult doSend(ChannelMessage message) { new DeliveryResult.Success("x") }
    }
}
