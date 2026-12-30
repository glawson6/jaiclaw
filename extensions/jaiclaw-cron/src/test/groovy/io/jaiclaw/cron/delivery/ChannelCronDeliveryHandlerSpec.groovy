package io.jaiclaw.cron.delivery

import io.jaiclaw.channel.ChannelAdapter
import io.jaiclaw.channel.ChannelMessage
import io.jaiclaw.channel.ChannelMessageHandler
import io.jaiclaw.channel.ChannelRegistry
import io.jaiclaw.channel.DeliveryResult
import io.jaiclaw.core.model.CronJob
import io.jaiclaw.core.model.CronJobResult
import spock.lang.Specification
import spock.lang.Unroll

import java.time.Instant

class ChannelCronDeliveryHandlerSpec extends Specification {

    /** Stub adapter that records outbound messages. */
    static class RecordingAdapter implements ChannelAdapter {
        final String id
        final List<ChannelMessage> sent = []
        DeliveryResult reply = new DeliveryResult.Success("m-1")

        RecordingAdapter(String id) { this.id = id }

        String channelId() { id }
        String displayName() { id }
        void start(ChannelMessageHandler handler) {}
        DeliveryResult sendMessage(ChannelMessage message) { sent << message; reply }
        void stop() {}
        boolean isRunning() { true }
    }

    RecordingAdapter telegram = new RecordingAdapter("telegram")
    ChannelRegistry registry = new ChannelRegistry()
    ChannelCronDeliveryHandler handler

    def setup() {
        registry.register(telegram)
        handler = new ChannelCronDeliveryHandler(registry)
    }

    private static CronJob job(String channel, String target) {
        CronJob.builder().id("j1").name("Briefing").schedule("0 7 * * *").prompt("p")
                .deliveryChannel(channel).deliveryTarget(target).enabled(true).build()
    }

    private static CronJobResult ok(String text) {
        new CronJobResult.Success("j1", "r1", text, Instant.now())
    }

    def "sends a successful response to the job's channel and target"() {
        when:
        handler.deliver(job("telegram", "12345"), ok("Good morning! Sunny, 21C."))

        then:
        telegram.sent.size() == 1
        with(telegram.sent[0]) {
            channelId() == "telegram"
            peerId() == "12345"
            content() == "Good morning! Sunny, 21C."
            direction() == ChannelMessage.Direction.OUTBOUND
        }
    }

    @Unroll
    def "sends nothing when #why"() {
        when:
        handler.deliver(job(channel, target), result)

        then:
        telegram.sent.isEmpty()
        noExceptionThrown()

        where:
        why                          | channel    | target  | result
        "the run failed"             | "telegram" | "12345" | new CronJobResult.Failure("j1", "r1", "boom", Instant.now())
        "no delivery channel"        | null       | "12345" | ok("hello")
        "no delivery target"         | "telegram" | null    | ok("hello")
        "the response is null"       | "telegram" | "12345" | ok(null)
        "the response is blank"      | "telegram" | "12345" | ok("   \n")
        "the response is NO_UPDATE"  | "telegram" | "12345" | ok(ChannelCronDeliveryHandler.NO_UPDATE)
        "NO_UPDATE with whitespace"  | "telegram" | "12345" | ok("  NO_UPDATE\n")
        "the channel is unknown"     | "slack"    | "C01"   | ok("hello")
    }

    def "a response that merely mentions NO_UPDATE is still delivered"() {
        when:
        handler.deliver(job("telegram", "1"), ok("Prices changed (not NO_UPDATE)"))

        then:
        telegram.sent.size() == 1
    }

    def "a delivery failure is logged, not thrown"() {
        given:
        telegram.reply = new DeliveryResult.Failure("429", "rate limited", true)

        when:
        handler.deliver(job("telegram", "1"), ok("hello"))

        then:
        noExceptionThrown()
        telegram.sent.size() == 1
    }
}
