package io.jaiclaw.reminders

import io.jaiclaw.channel.ChannelAdapter
import io.jaiclaw.channel.ChannelMessage
import io.jaiclaw.channel.ChannelMessageHandler
import io.jaiclaw.channel.DeliveryResult

/** Channel stub that records messages; {@code fail} / {@code throwing} simulate broken channels. */
class RecordingChannel implements ChannelAdapter {

    final String id
    final List<String> log
    final List<ChannelMessage> sent = []
    boolean fail = false
    boolean throwing = false

    RecordingChannel(String id, List<String> log = []) {
        this.id = id
        this.log = log
    }

    String channelId() { id }

    String displayName() { id }

    void start(ChannelMessageHandler handler) {}

    DeliveryResult sendMessage(ChannelMessage message) {
        if (throwing) throw new IllegalStateException("boom")
        if (fail) return new DeliveryResult.Failure("DOWN", "channel down", true)
        sent << message
        log << "send:" + id
        new DeliveryResult.Success("m" + sent.size())
    }

    void stop() {}

    boolean isRunning() { true }
}
