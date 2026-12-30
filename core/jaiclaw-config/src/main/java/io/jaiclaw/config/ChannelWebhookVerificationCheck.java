package io.jaiclaw.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Startup checks for inbound webhook authentication (2.0.0, SEV-006).
 *
 * <p>{@code /webhook/**} is {@code permitAll} in every security mode — a chat
 * platform cannot present a JaiClaw credential — so the platform's own signature
 * or secret token is the only thing that authenticates an inbound webhook.
 * Verification is therefore on by default, and a channel that receives webhooks
 * with verification on but no secret configured refuses to start: the adapter
 * would otherwise reject every request at runtime, which is a broken channel
 * that looks like a working one.
 *
 * <p>The checks apply only to channels that are enabled <em>and</em> receive
 * webhooks. Telegram long polling (no {@code webhook-url}), Slack Socket Mode
 * ({@code app-token} set) and the Discord Gateway WebSocket ({@code use-gateway=true})
 * open an outbound connection, need no webhook secret, and are never failed here.
 * LINE is webhook-only.
 *
 * <p>Turning verification off for a webhook channel is still allowed (for a
 * deployment that authenticates webhooks upstream), but logs a WARN.
 */
public final class ChannelWebhookVerificationCheck {

    private static final Logger log = LoggerFactory.getLogger(ChannelWebhookVerificationCheck.class);

    private ChannelWebhookVerificationCheck() {
    }

    /**
     * @throws IllegalStateException when Telegram is enabled in webhook mode with
     *                               verification on and no secret token
     */
    public static void requireTelegram(ChannelsProperties.TelegramProperties telegram) {
        if (telegram == null || !telegram.enabled() || !telegram.webhookMode()) {
            return;
        }
        if (!telegram.verifyWebhook()) {
            log.warn("Telegram webhook verification is OFF (jaiclaw.channels.telegram.verify-webhook=false) "
                    + "while webhook mode is active. /webhook/** is permitAll, so anyone who learns the "
                    + "webhook URL can inject messages as any Telegram user.");
            return;
        }
        if (isBlank(telegram.webhookSecretToken())) {
            throw new IllegalStateException(
                    "Telegram channel is enabled in webhook mode (jaiclaw.channels.telegram.webhook-url is set) "
                            + "with webhook verification on (jaiclaw.channels.telegram.verify-webhook defaults to "
                            + "true), but jaiclaw.channels.telegram.webhook-secret-token is not set. Every inbound "
                            + "webhook would be rejected. Set jaiclaw.channels.telegram.webhook-secret-token (it is "
                            + "registered with Telegram as secret_token), or remove webhook-url to use long polling.");
        }
    }

    /**
     * @throws IllegalStateException when Slack is enabled in Events API (webhook)
     *                               mode with verification on and no signing secret
     */
    public static void requireSlack(ChannelsProperties.SlackProperties slack) {
        if (slack == null || !slack.enabled() || !slack.webhookMode()) {
            return;
        }
        if (!slack.verifySignature()) {
            log.warn("Slack webhook signature verification is OFF (jaiclaw.channels.slack.verify-signature=false) "
                    + "while Events API webhook mode is active. /webhook/** is permitAll, so anyone who learns "
                    + "the webhook URL can inject messages as any Slack user.");
            return;
        }
        if (isBlank(slack.signingSecret())) {
            throw new IllegalStateException(
                    "Slack channel is enabled in Events API webhook mode (no jaiclaw.channels.slack.app-token) "
                            + "with signature verification on (jaiclaw.channels.slack.verify-signature defaults to "
                            + "true), but jaiclaw.channels.slack.signing-secret is not set. Every inbound webhook "
                            + "would be rejected. Set jaiclaw.channels.slack.signing-secret (Slack app > Basic "
                            + "Information > Signing Secret), or set jaiclaw.channels.slack.app-token to use Socket Mode.");
        }
    }

    /**
     * @throws IllegalStateException when LINE is enabled with verification on and
     *                               no channel secret (LINE is webhook-only)
     */
    public static void requireLine(ChannelsProperties.LineProperties line) {
        if (line == null || !line.enabled()) {
            return;
        }
        if (!line.verifySignature()) {
            log.warn("LINE webhook signature verification is OFF (jaiclaw.channels.line.verify-signature=false). "
                    + "Anyone who can reach the LINE webhook endpoint can inject messages as any LINE user.");
            return;
        }
        if (isBlank(line.channelSecret())) {
            throw new IllegalStateException(
                    "LINE channel is enabled with signature verification on (jaiclaw.channels.line.verify-signature "
                            + "defaults to true), but jaiclaw.channels.line.channel-secret is not set. Every inbound "
                            + "webhook would be rejected. Set jaiclaw.channels.line.channel-secret (LINE Developers "
                            + "console > Basic settings > Channel secret).");
        }
    }

    /**
     * @throws IllegalStateException when Discord is enabled in Interactions webhook
     *                               mode with verification on and no application public key
     */
    public static void requireDiscord(ChannelsProperties.DiscordProperties discord) {
        if (discord == null || !discord.enabled() || !discord.webhookMode()) {
            return;
        }
        if (!discord.verifySignature()) {
            log.warn("Discord interaction signature verification is OFF (jaiclaw.channels.discord.verify-signature=false) "
                    + "while Interactions webhook mode is active. /webhook/** is permitAll, so anyone who learns "
                    + "the webhook URL can inject interactions as any Discord user.");
            return;
        }
        if (isBlank(discord.publicKey())) {
            throw new IllegalStateException(
                    "Discord channel is enabled in Interactions webhook mode (jaiclaw.channels.discord.use-gateway "
                            + "is false) with signature verification on (jaiclaw.channels.discord.verify-signature "
                            + "defaults to true), but jaiclaw.channels.discord.public-key is not set. Every inbound "
                            + "interaction would be rejected. Set jaiclaw.channels.discord.public-key (Discord "
                            + "Developer Portal > your application > General Information > Public Key), or set "
                            + "jaiclaw.channels.discord.use-gateway=true to use the Gateway WebSocket.");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
