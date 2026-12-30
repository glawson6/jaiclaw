package io.jaiclaw.gateway.webhook.sender;

import io.jaiclaw.core.tool.ToolProfile;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Tool profile for <em>verified, allow-listed</em> webhook senders (2.0.0, opt-in).
 * Prefix: {@code jaiclaw.gateway.webhook}.
 *
 * <pre>{@code
 * jaiclaw:
 *   gateway:
 *     webhook:
 *       verified-sender-tool-profiles:
 *         telegram: MESSAGING
 * }</pre>
 *
 * <p>Every {@code POST /webhook/{channelId}} dispatch is clamped to
 * {@code WEBHOOK_SAFE}. A channel listed here lifts that clamp to the given profile
 * for a message that arrived through the webhook path, passed the channel's
 * signature verification <em>and</em> came from a sender on the channel's
 * non-empty allow-list. Every other message keeps {@code WEBHOOK_SAFE}. Unset (the
 * default) is exactly the pre-2.0.0 behaviour.
 *
 * <p>Exactly one public constructor (Boot 4 record-binder rule); programmatic
 * defaults come from {@link #defaults()}.
 *
 * @param verifiedSenderToolProfiles   channel id → profile for verified,
 *                                     allow-listed senders. Must be above
 *                                     {@code WEBHOOK_SAFE}; above {@code MESSAGING}
 *                                     ({@code CODING}, {@code FULL}) only with
 *                                     {@code allow-privileged-verified-sender-profiles}.
 * @param allowPrivilegedVerifiedSenderProfiles permits {@code CODING} / {@code FULL}
 *                                     in the map. Default {@code false}: a chat
 *                                     message, even from a known person, should not
 *                                     reach shell or file tools by default.
 */
@ConfigurationProperties(prefix = "jaiclaw.gateway.webhook")
public record WebhookSenderProfileProperties(
        Map<String, ToolProfile> verifiedSenderToolProfiles,
        @DefaultValue("false") boolean allowPrivilegedVerifiedSenderProfiles
) {

    /** Property path of the channel → profile map, for error messages. */
    public static final String PROFILES_PROPERTY = "jaiclaw.gateway.webhook.verified-sender-tool-profiles";

    /** Property path of the privileged-profile opt-in, for error messages. */
    public static final String ALLOW_PRIVILEGED_PROPERTY =
            "jaiclaw.gateway.webhook.allow-privileged-verified-sender-profiles";

    /** The highest profile allowed without {@link #ALLOW_PRIVILEGED_PROPERTY}. */
    public static final ToolProfile DEFAULT_CAP = ToolProfile.MESSAGING;

    public WebhookSenderProfileProperties {
        Map<String, ToolProfile> copy = new LinkedHashMap<>();
        if (verifiedSenderToolProfiles != null) {
            verifiedSenderToolProfiles.forEach((k, v) -> {
                if (k != null && !k.isBlank()) copy.put(k.trim(), v);
            });
        }
        verifiedSenderToolProfiles = java.util.Collections.unmodifiableMap(copy);
    }

    /** Nothing configured: every webhook keeps WEBHOOK_SAFE. */
    public static WebhookSenderProfileProperties defaults() {
        return new WebhookSenderProfileProperties(Map.of(), false);
    }

    /** True when at least one channel is configured. */
    public boolean isConfigured() {
        return !verifiedSenderToolProfiles.isEmpty();
    }
}
