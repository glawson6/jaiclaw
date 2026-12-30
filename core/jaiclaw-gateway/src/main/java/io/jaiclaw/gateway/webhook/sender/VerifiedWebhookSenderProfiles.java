package io.jaiclaw.gateway.webhook.sender;

import io.jaiclaw.channel.ChannelAdapter;
import io.jaiclaw.channel.ChannelMessage;
import io.jaiclaw.channel.ChannelRegistry;
import io.jaiclaw.core.tool.ToolProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Lifts the {@code WEBHOOK_SAFE} clamp for verified, allow-listed webhook senders
 * (1.5.0, opt-in via {@link WebhookSenderProfileProperties}).
 *
 * <p>{@link io.jaiclaw.gateway.GatewayController#webhook} still clamps every
 * {@code /webhook/{channelId}} dispatch to {@code WEBHOOK_SAFE} <em>before</em>
 * the adapter runs. Only once the adapter has verified the request and accepted
 * the sender — i.e. when it hands the message to {@code GatewayService.onMessage}
 * — does {@link #resolve} get a chance to raise it, and then only when all of:
 * <ol>
 *   <li>an {@link InboundWebhookContext} is active on this thread for the
 *       message's channel (the message arrived through the webhook path — a
 *       polled or socket message never qualifies);</li>
 *   <li>the channel is configured here;</li>
 *   <li>the channel's {@link WebhookSenderVerifier} confirms the request passed
 *       signature verification and the sender is on the non-empty allow-list.</li>
 * </ol>
 * Otherwise the profile passed in is returned unchanged. The elevated profile is
 * further capped by any profile the HTTP caller itself carried, so it can never
 * widen an authenticated caller's grant.
 *
 * <p>Construct with {@link #create}, which performs the startup validation.
 */
public final class VerifiedWebhookSenderProfiles {

    private static final Logger log = LoggerFactory.getLogger(VerifiedWebhookSenderProfiles.class);

    private final Map<String, ToolProfile> profiles;
    private final Map<String, WebhookSenderVerifier> verifiers;

    private VerifiedWebhookSenderProfiles(Map<String, ToolProfile> profiles,
                                          Map<String, WebhookSenderVerifier> verifiers) {
        this.profiles = Map.copyOf(profiles);
        this.verifiers = Map.copyOf(verifiers);
    }

    /** A policy that never elevates — the behaviour when nothing is configured. */
    public static VerifiedWebhookSenderProfiles disabled() {
        return new VerifiedWebhookSenderProfiles(Map.of(), Map.of());
    }

    /**
     * Validates the configuration and builds the policy.
     *
     * @param properties       the configured channel → profile map
     * @param channelRegistry  registered adapters; an adapter that implements
     *                         {@link WebhookSenderVerifier} is used as its own verifier
     * @param extraVerifiers   verifier beans (e.g. the starter's Telegram verifier);
     *                         an adapter's own implementation wins over these
     * @throws IllegalStateException naming the property and the unmet precondition when
     *                               a configured channel is not registered, has no
     *                               verifier, has verification disabled or no allow-list,
     *                               or asks for a profile above the permitted cap
     */
    public static VerifiedWebhookSenderProfiles create(WebhookSenderProfileProperties properties,
                                                       ChannelRegistry channelRegistry,
                                                       Collection<WebhookSenderVerifier> extraVerifiers) {
        if (properties == null || !properties.isConfigured()) {
            return disabled();
        }
        Map<String, WebhookSenderVerifier> available = new LinkedHashMap<>();
        if (extraVerifiers != null) {
            for (WebhookSenderVerifier v : extraVerifiers) {
                if (v != null && v.channelId() != null) available.putIfAbsent(v.channelId(), v);
            }
        }
        if (channelRegistry != null) {
            for (ChannelAdapter adapter : channelRegistry.all()) {
                if (adapter instanceof WebhookSenderVerifier own) {
                    available.put(adapter.channelId(), own);
                }
            }
        }

        List<String> errors = new ArrayList<>();
        Map<String, WebhookSenderVerifier> chosen = new LinkedHashMap<>();
        for (Map.Entry<String, ToolProfile> e : properties.verifiedSenderToolProfiles().entrySet()) {
            String channelId = e.getKey();
            ToolProfile profile = e.getValue();
            String prop = WebhookSenderProfileProperties.PROFILES_PROPERTY + "." + channelId;
            if (profile == null) {
                errors.add(prop + " has no profile value");
                continue;
            }
            if (profile.privilege() <= ToolProfile.WEBHOOK_SAFE.privilege()) {
                errors.add(prop + "=" + profile + " is not above WEBHOOK_SAFE, which every webhook "
                        + "already gets; use MESSAGING (or remove the entry)");
                continue;
            }
            if (profile.privilege() > WebhookSenderProfileProperties.DEFAULT_CAP.privilege()
                    && !properties.allowPrivilegedVerifiedSenderProfiles()) {
                errors.add(prop + "=" + profile + " exceeds " + WebhookSenderProfileProperties.DEFAULT_CAP
                        + "; set " + WebhookSenderProfileProperties.ALLOW_PRIVILEGED_PROPERTY
                        + "=true to grant CODING or FULL to webhook senders");
                continue;
            }
            if (channelRegistry == null || !channelRegistry.contains(channelId)) {
                errors.add(prop + ": channel '" + channelId + "' is not registered (no enabled "
                        + "channel adapter has that id)");
                continue;
            }
            WebhookSenderVerifier verifier = available.get(channelId);
            if (verifier == null) {
                errors.add(prop + ": channel '" + channelId + "' cannot verify its webhook senders "
                        + "(no WebhookSenderVerifier is registered for it)");
                continue;
            }
            List<String> unmet = verifier.unmetPreconditions();
            if (unmet != null && !unmet.isEmpty()) {
                for (String u : unmet) {
                    errors.add(prop + ": " + u);
                }
                continue;
            }
            chosen.put(channelId, verifier);
        }
        if (!errors.isEmpty()) {
            throw new IllegalStateException("Invalid verified webhook sender configuration:\n  - "
                    + String.join("\n  - ", errors));
        }
        for (String channelId : chosen.keySet()) {
            log.info("webhook channel '{}': verified allow-listed senders get tool profile {} "
                    + "(others: WEBHOOK_SAFE)", channelId, properties.verifiedSenderToolProfiles().get(channelId));
        }
        return new VerifiedWebhookSenderProfiles(properties.verifiedSenderToolProfiles(), chosen);
    }

    /** Channels whose verified senders are elevated. */
    public Map<String, ToolProfile> profiles() {
        return profiles;
    }

    /**
     * The profile an accepted inbound message runs with.
     *
     * @param message the message the adapter accepted
     * @param current the profile it would otherwise run with (the WEBHOOK_SAFE clamp
     *                on the webhook path)
     * @return the configured profile for a verified, allow-listed webhook sender;
     *         {@code current} in every other case
     */
    public ToolProfile resolve(ChannelMessage message, ToolProfile current) {
        if (profiles.isEmpty() || message == null) {
            return current;
        }
        Optional<InboundWebhook> webhook = InboundWebhookContext.current();
        if (webhook.isEmpty()) {
            return current;
        }
        InboundWebhook request = webhook.get();
        String channelId = message.channelId();
        if (channelId == null || !channelId.equals(request.channelId())) {
            return current;
        }
        ToolProfile configured = profiles.get(channelId);
        WebhookSenderVerifier verifier = verifiers.get(channelId);
        if (configured == null || verifier == null) {
            return current;
        }
        boolean verified;
        try {
            verified = verifier.isVerifiedAllowListedSender(request, message);
        } catch (RuntimeException e) {
            log.warn("webhook channel '{}': sender verification threw ({}); keeping {}",
                    channelId, e.getMessage(), current);
            return current;
        }
        if (!verified) {
            log.debug("webhook channel '{}': sender not verified/allow-listed; keeping {}", channelId, current);
            return current;
        }
        ToolProfile elevated = request.callerProfile() == null
                ? configured
                : ToolProfile.narrowest(request.callerProfile(), configured);
        log.debug("webhook channel '{}': verified allow-listed sender; tool profile {}", channelId, elevated);
        return elevated;
    }
}
