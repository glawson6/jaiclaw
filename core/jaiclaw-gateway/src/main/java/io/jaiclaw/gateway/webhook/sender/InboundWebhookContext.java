package io.jaiclaw.gateway.webhook.sender;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Thread-local marker for "this thread is dispatching an inbound platform webhook".
 *
 * <p>Set by {@link io.jaiclaw.gateway.GatewayController#webhook} around
 * {@code WebhookDispatcher.dispatch(...)} and read by
 * {@link VerifiedWebhookSenderProfiles} when the adapter hands the accepted
 * message to {@code GatewayService.onMessage}. Every channel adapter in the
 * framework verifies and dispatches a webhook synchronously on the request
 * thread, which is what makes the marker visible there — an adapter that hands
 * off to another thread simply never sees it and keeps the WEBHOOK_SAFE clamp
 * (fail closed).
 *
 * <p>Always restored in a {@code finally} by {@link #within}, so it never leaks
 * to the next request served by the same thread.
 */
public final class InboundWebhookContext {

    private static final ThreadLocal<InboundWebhook> CURRENT = new ThreadLocal<>();

    private InboundWebhookContext() {
    }

    /** The webhook being dispatched on this thread, if any. */
    public static Optional<InboundWebhook> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    /**
     * Runs {@code action} with {@code webhook} as the current webhook, restoring
     * whatever was there before (normally nothing) afterwards.
     */
    public static <T> T within(InboundWebhook webhook, Supplier<T> action) {
        Objects.requireNonNull(webhook, "webhook");
        Objects.requireNonNull(action, "action");
        InboundWebhook previous = CURRENT.get();
        CURRENT.set(webhook);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }
}
