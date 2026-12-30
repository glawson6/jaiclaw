package io.jaiclaw.reminders.delivery;

import java.util.List;
import java.util.stream.Collectors;

/** Per-channel results of delivering one reminder. */
public record DeliveryReport(String reminderId, List<ChannelOutcome> outcomes) {

    public DeliveryReport {
        outcomes = outcomes == null ? List.of() : List.copyOf(outcomes);
    }

    /** True when at least one channel accepted the message. */
    public boolean anySucceeded() {
        return outcomes.stream().anyMatch(ChannelOutcome::succeeded);
    }

    public List<String> succeededChannels() {
        return outcomes.stream().filter(ChannelOutcome::succeeded).map(ChannelOutcome::channelId).toList();
    }

    /** {@code telegram=FAILED(timeout), email=NO_TARGET} — for logs and metadata. */
    public String failureSummary() {
        if (outcomes.isEmpty()) return "no channels";
        return outcomes.stream()
                .filter(o -> !o.succeeded())
                .map(o -> o.channelId() + "=" + o.status() + (o.detail() == null ? "" : "(" + o.detail() + ")"))
                .collect(Collectors.joining(", "));
    }
}
