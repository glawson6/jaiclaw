package io.jaiclaw.autoconfigure;

import io.jaiclaw.channel.ChannelMessage;
import io.jaiclaw.channel.util.WebhookSignatureUtil;
import io.jaiclaw.config.ChannelsProperties;
import io.jaiclaw.gateway.webhook.sender.InboundWebhook;
import io.jaiclaw.gateway.webhook.sender.WebhookSenderVerifier;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Gateway-side {@link WebhookSenderVerifier} for the Telegram channel, built from
 * {@code jaiclaw.channels.telegram.*} so the Telegram adapter module needs no change.
 *
 * <p>It does not trust that the adapter checked anything. For each message it
 * independently re-checks both conditions against the raw webhook request:
 * <ul>
 *   <li><b>Verified</b> — the request's {@code X-Telegram-Bot-Api-Secret-Token}
 *       header equals {@code webhook-secret-token} (constant-time compare). The
 *       adapter has already rejected a mismatch with 401; this is a second,
 *       independent check, so an adapter change that stops verifying cannot
 *       silently promote senders.</li>
 *   <li><b>Allow-listed</b> — the message's {@code sender_id} (the Telegram user,
 *       not the chat) is in the non-empty {@code allowed-users} list.</li>
 * </ul>
 *
 * <p>Startup preconditions ({@link #unmetPreconditions()}): Telegram enabled, in
 * webhook mode, {@code verify-webhook=true} with a secret token, and a non-empty
 * {@code allowed-users}.
 */
public final class TelegramWebhookSenderVerifier implements WebhookSenderVerifier {

    /** Telegram's channel id. */
    public static final String CHANNEL_ID = "telegram";

    /** Header Telegram sends the registered {@code secret_token} in. */
    public static final String SECRET_HEADER = "X-Telegram-Bot-Api-Secret-Token";

    /** {@code platformData} key the Telegram adapter puts the sender's user id under. */
    public static final String SENDER_ID_KEY = "sender_id";

    private final ChannelsProperties.TelegramProperties telegram;
    private final Set<String> allowedUserIds;

    public TelegramWebhookSenderVerifier(ChannelsProperties.TelegramProperties telegram) {
        this.telegram = telegram;
        this.allowedUserIds = telegram == null ? Set.of() : telegram.allowedUserIds();
    }

    @Override
    public String channelId() {
        return CHANNEL_ID;
    }

    @Override
    public List<String> unmetPreconditions() {
        List<String> unmet = new ArrayList<>();
        if (telegram == null || !telegram.enabled()) {
            unmet.add("jaiclaw.channels.telegram.enabled is not true");
            return unmet;
        }
        if (!telegram.webhookMode()) {
            unmet.add("jaiclaw.channels.telegram.webhook-url is not set — long polling receives no "
                    + "webhooks, so there is no webhook sender to verify");
        }
        if (!telegram.verifyWebhook()) {
            unmet.add("jaiclaw.channels.telegram.verify-webhook is false (webhook verification disabled)");
        } else if (isBlank(telegram.webhookSecretToken())) {
            unmet.add("jaiclaw.channels.telegram.webhook-secret-token is not set (webhook verification "
                    + "cannot run)");
        }
        if (allowedUserIds.isEmpty()) {
            unmet.add("jaiclaw.channels.telegram.allowed-users is empty (no sender allow-list)");
        }
        return unmet;
    }

    @Override
    public boolean isVerifiedAllowListedSender(InboundWebhook webhook, ChannelMessage message) {
        if (webhook == null || message == null || !unmetPreconditions().isEmpty()) {
            return false;
        }
        if (!CHANNEL_ID.equals(webhook.channelId()) || !CHANNEL_ID.equals(message.channelId())) {
            return false;
        }
        String provided = webhook.header(SECRET_HEADER);
        if (provided == null
                || !WebhookSignatureUtil.constantTimeEquals(provided, telegram.webhookSecretToken())) {
            return false;
        }
        Object sender = message.platformData().get(SENDER_ID_KEY);
        String senderId = sender == null ? null : String.valueOf(sender);
        return senderId != null && !senderId.isBlank() && allowedUserIds.contains(senderId);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
