package io.jaiclaw.gateway.webhook.sender;

import io.jaiclaw.core.tool.ToolProfile;

import java.util.Locale;
import java.util.Map;

/**
 * The raw {@code POST /webhook/{channelId}} request currently being dispatched on
 * this thread, as {@link io.jaiclaw.gateway.GatewayController} received it.
 *
 * <p>Carried so a {@link WebhookSenderVerifier} can re-check the platform's
 * signature or secret token itself instead of trusting that the adapter did.
 *
 * @param channelId     the {@code {channelId}} path segment
 * @param headers       request headers; looked up case-insensitively via {@link #header(String)}
 * @param body          raw request body (needed by HMAC-signed platforms)
 * @param callerProfile the tool profile the request carried <em>before</em> the
 *                      WEBHOOK_SAFE clamp — null for an unauthenticated caller, which
 *                      is the normal case for a platform webhook
 */
public record InboundWebhook(
        String channelId,
        Map<String, String> headers,
        String body,
        ToolProfile callerProfile
) {
    public InboundWebhook {
        headers = headers == null ? Map.of() : Map.copyOf(headers);
        body = body == null ? "" : body;
    }

    /** The named header's value, ignoring case; null when absent. */
    public String header(String name) {
        if (name == null) return null;
        String direct = headers.get(name);
        if (direct != null) return direct;
        String lower = name.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().toLowerCase(Locale.ROOT).equals(lower)) {
                return e.getValue();
            }
        }
        return null;
    }
}
