package io.jaiclaw.channel.line

import io.jaiclaw.channel.ChannelMessageHandler
import spock.lang.Specification

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.net.http.HttpClient

/**
 * SEV-006 / SEV-030: before 1.5.0 LINE verified the signature only when a channel
 * secret was configured <em>and</em> the request carried {@code X-Line-Signature},
 * so a forged request simply omitted the header. With verification on (the
 * default) a missing header, a bad signature and a missing secret all drop the
 * request before any event reaches the agent.
 */
class LineWebhookVerificationSpec extends Specification {

    static final String SECRET = "test-secret"
    static final String BODY = '''{"events":[{"type":"message",
        "source":{"type":"user","userId":"U1234567890"},
        "replyToken":"r1",
        "message":{"id":"m1","type":"text","text":"hello"}}]}'''

    ChannelMessageHandler handler = Mock(ChannelMessageHandler)

    private LineAdapter started(LineConfig config) {
        LineAdapter adapter = new LineAdapter(config, Mock(HttpClient))
        adapter.start(handler)
        return adapter
    }

    private static String sign(String body, String secret) {
        Mac mac = Mac.getInstance("HmacSHA256")
        mac.init(new SecretKeySpec(secret.getBytes("UTF-8"), "HmacSHA256"))
        return Base64.getEncoder().encodeToString(mac.doFinal(body.getBytes("UTF-8")))
    }

    def "verification is on by default"() {
        expect:
        new LineConfig("t", SECRET, true, Set.of()).verifySignature()
        LineConfig.builder().build().verifySignature()
        LineConfig.DISABLED.verifySignature()
    }

    def "a request with no X-Line-Signature header is refused"() {
        given:
        LineAdapter adapter = started(new LineConfig("t", SECRET, true, Set.of()))

        when:
        adapter.processWebhookPayload(BODY, signature)

        then:
        0 * handler.onMessage(_)

        cleanup:
        adapter.stop()

        where:
        signature << [null, "", "  "]
    }

    def "a request with a bad signature is refused"() {
        given:
        LineAdapter adapter = started(new LineConfig("t", SECRET, true, Set.of()))

        when:
        adapter.processWebhookPayload(BODY, sign(BODY, "wrong-secret"))

        then:
        0 * handler.onMessage(_)

        cleanup:
        adapter.stop()
    }

    def "verification on with no channel secret refuses even a 'signed' request"() {
        given:
        LineAdapter adapter = started(new LineConfig("t", "", true, Set.of()))

        when:
        adapter.processWebhookPayload(BODY, sign(BODY, "any-key"))

        then:
        0 * handler.onMessage(_)

        cleanup:
        adapter.stop()
    }

    def "a correctly signed request is dispatched"() {
        given:
        LineAdapter adapter = started(new LineConfig("t", SECRET, true, Set.of()))

        when:
        adapter.processWebhookPayload(BODY, sign(BODY, SECRET))

        then:
        1 * handler.onMessage({ it.content() == "hello" })

        cleanup:
        adapter.stop()
    }

    def "verification explicitly off accepts unsigned requests (the documented opt-out)"() {
        given:
        LineAdapter adapter = started(LineConfig.builder()
                .channelAccessToken("t").enabled(true).verifySignature(false).build())

        when:
        adapter.processWebhookPayload(BODY, null)

        then:
        1 * handler.onMessage(_)

        cleanup:
        adapter.stop()
    }
}
