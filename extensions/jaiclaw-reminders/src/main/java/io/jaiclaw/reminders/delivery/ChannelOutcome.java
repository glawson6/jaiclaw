package io.jaiclaw.reminders.delivery;

/**
 * Result of sending one reminder message to one channel.
 *
 * @param channelId the channel
 * @param status    what happened
 * @param detail    platform message id on success, error text otherwise
 */
public record ChannelOutcome(String channelId, Status status, String detail) {

    public enum Status {
        SENT,
        /** The adapter returned a failure or threw. */
        FAILED,
        /** No adapter with that id is registered. */
        UNKNOWN_CHANNEL,
        /** No {@code jaiclaw.reminders.targets.<channel>} is configured. */
        NO_TARGET
    }

    public boolean succeeded() {
        return status == Status.SENT;
    }
}
