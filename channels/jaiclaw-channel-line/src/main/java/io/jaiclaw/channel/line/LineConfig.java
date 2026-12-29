package io.jaiclaw.channel.line;

import java.util.Set;

/**
 * Configuration for the LINE channel adapter.
 *
 * @param channelAccessToken LINE channel access token for outbound messaging
 * @param channelSecret      LINE channel secret for webhook signature verification
 * @param enabled            whether the adapter is enabled
 * @param allowedSenderIds   LINE user IDs allowed to send messages (empty = allow all)
 * @param verifySignature    verify {@code X-Line-Signature} on every webhook. On by default
 *                           (1.5.0, SEV-006/SEV-030): with it on, a request with no signature
 *                           header, a bad signature, or no configured channel secret is refused.
 */
public record LineConfig(
        String channelAccessToken,
        String channelSecret,
        boolean enabled,
        Set<String> allowedSenderIds,
        boolean verifySignature
) {
    public LineConfig {
        if (channelAccessToken == null) channelAccessToken = "";
        if (channelSecret == null) channelSecret = "";
        if (allowedSenderIds == null) allowedSenderIds = Set.of();
    }

    /**
     * Pre-1.5.0 shape. Verification is on — before 1.5.0 it was on only when a
     * secret was configured and the request carried the header.
     */
    public LineConfig(String channelAccessToken, String channelSecret, boolean enabled,
                      Set<String> allowedSenderIds) {
        this(channelAccessToken, channelSecret, enabled, allowedSenderIds, true);
    }

    public boolean isSenderAllowed(String senderId) {
        return allowedSenderIds.isEmpty() || allowedSenderIds.contains(senderId);
    }

    public static final LineConfig DISABLED = new LineConfig("", "", false, Set.of(), true);

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private String channelAccessToken;
        private String channelSecret;
        private boolean enabled;
        private Set<String> allowedSenderIds;
        private boolean verifySignature = true;

        public Builder channelAccessToken(String channelAccessToken) { this.channelAccessToken = channelAccessToken; return this; }
        public Builder channelSecret(String channelSecret) { this.channelSecret = channelSecret; return this; }
        public Builder enabled(boolean enabled) { this.enabled = enabled; return this; }
        public Builder allowedSenderIds(Set<String> allowedSenderIds) { this.allowedSenderIds = allowedSenderIds; return this; }
        public Builder verifySignature(boolean verifySignature) { this.verifySignature = verifySignature; return this; }

        public LineConfig build() {
            return new LineConfig(channelAccessToken, channelSecret, enabled, allowedSenderIds, verifySignature);
        }
    }
}
