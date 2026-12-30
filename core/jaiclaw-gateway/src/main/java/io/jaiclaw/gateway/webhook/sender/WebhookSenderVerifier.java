package io.jaiclaw.gateway.webhook.sender;

import io.jaiclaw.channel.ChannelMessage;

import java.util.List;

/**
 * SPI: can a channel vouch that an inbound webhook message came from a known person?
 *
 * <p>Consulted by {@link VerifiedWebhookSenderProfiles} only for channels listed
 * under {@code jaiclaw.gateway.webhook.verified-sender-tool-profiles}. A channel
 * with no verifier cannot be configured there — startup fails.
 *
 * <p>Implement it on the channel adapter itself (an adapter bean that also
 * implements this interface is picked up from the {@code ChannelRegistry}) or as a
 * separate bean. Both answers must be conservative: when in doubt, return
 * "not verified" — the message then keeps the WEBHOOK_SAFE clamp.
 */
public interface WebhookSenderVerifier {

    /** The channel this verifier answers for, e.g. {@code "telegram"}. */
    String channelId();

    /**
     * Preconditions for elevating this channel's senders that the current
     * configuration does not meet, each naming the property to set — e.g.
     * {@code "jaiclaw.channels.telegram.allowed-users is empty (no sender allow-list)"}.
     * Empty when the channel is eligible. Checked once at startup.
     */
    List<String> unmetPreconditions();

    /**
     * True only when {@code message}, delivered by {@code webhook}, passed the
     * channel's signature / secret-token verification <em>and</em> its sender is
     * on the channel's non-empty allow-list. Called after the adapter accepted
     * the message, on the webhook request thread.
     */
    boolean isVerifiedAllowListedSender(InboundWebhook webhook, ChannelMessage message);
}
