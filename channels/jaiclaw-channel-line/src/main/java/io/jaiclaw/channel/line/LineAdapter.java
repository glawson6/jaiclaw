package io.jaiclaw.channel.line;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import io.jaiclaw.channel.AbstractChannelAdapter;
import io.jaiclaw.channel.ChannelMessage;
import io.jaiclaw.channel.util.WebhookSignatureUtil;
import io.jaiclaw.channel.DeliveryResult;
import io.jaiclaw.channel.chunking.PlatformLimits;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

/**
 * LINE messaging channel adapter.
 *
 * <p>Uses the LINE Messaging API for outbound messages (push/reply) and
 * processes inbound webhook events from LINE's platform.
 *
 * <p>Inbound: webhook events are dispatched via {@link #processWebhookPayload(String, String)}.
 * Outbound: uses LINE Messaging API push endpoint via HTTP client.
 *
 * <p>0.8.0 P3.3: now extends {@link AbstractChannelAdapter}.
 *
 * <p>Note: LINE signs webhooks using Base64-encoded HMAC-SHA256, which
 * differs from the hex format used by the shared
 * {@link io.jaiclaw.channel.util.WebhookSignatureUtil}; the signature
 * helper remains inline here.
 */
public class LineAdapter extends AbstractChannelAdapter {

    private static final Logger log = LoggerFactory.getLogger(LineAdapter.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String LINE_API_BASE = "https://api.line.me/v2/bot";

    private final LineConfig config;
    private HttpClient httpClient;

    public LineAdapter(LineConfig config) {
        super("line", "LINE", PlatformLimits.LINE);
        this.config = config;
    }

    // Visible for testing
    LineAdapter(LineConfig config, HttpClient httpClient) {
        super("line", "LINE", PlatformLimits.LINE);
        this.config = config;
        this.httpClient = httpClient;
    }

    @Override
    protected void doStart() {
        if (httpClient == null) {
            httpClient = HttpClient.newHttpClient();
        }
        log.info("LINE adapter started");
    }

    @Override
    protected void doStop() {
        // No resources to release.
    }

    @Override
    protected DeliveryResult doSend(ChannelMessage message) {
        try {
            // Check if we have a replyToken to use reply API, otherwise use push API
            String replyToken = message.platformData() != null
                    ? (String) message.platformData().get("replyToken")
                    : null;

            if (replyToken != null && !replyToken.isEmpty()) {
                return sendReply(replyToken, message.content());
            } else {
                return sendPush(message.peerId(), message.content());
            }
        } catch (Exception e) {
            log.error("Failed to send LINE message to {}", message.peerId(), e);
            return new DeliveryResult.Failure("send_failed", e.getMessage(), true);
        }
    }

    /**
     * Process a LINE webhook payload. Called by the webhook endpoint.
     *
     * @param body      the raw request body
     * @param signature the X-Line-Signature header value
     */
    public void processWebhookPayload(String body, String signature) {
        if (body == null || body.isEmpty()) return;

        if (!isWebhookAuthentic(body, signature)) {
            return;
        }

        try {
            JsonNode root = MAPPER.readTree(body);
            JsonNode events = root.path("events");
            if (!events.isArray()) return;

            for (JsonNode event : events) {
                processEvent(event);
            }
        } catch (Exception e) {
            log.warn("Failed to process LINE webhook payload: {}", e.getMessage());
        }
    }

    /**
     * Webhook authentication gate (1.5.0, SEV-006/SEV-030). Before 1.5.0 the check
     * ran only when a channel secret was configured <em>and</em> the request carried
     * {@code X-Line-Signature}, so omitting the header skipped verification. With
     * {@code verifySignature} on, a missing secret, a missing header and a bad
     * signature are all refused.
     */
    boolean isWebhookAuthentic(String body, String signature) {
        if (!config.verifySignature()) {
            return true;
        }
        if (config.channelSecret().isEmpty()) {
            log.error("LINE verify-signature=true but channel-secret is not set — rejecting webhook. "
                    + "Set jaiclaw.channels.line.channel-secret.");
            return false;
        }
        if (signature == null || signature.isBlank()) {
            log.warn("LINE webhook rejected: X-Line-Signature header missing");
            return false;
        }
        if (!verifySignature(body, signature)) {
            log.warn("LINE webhook signature verification failed");
            return false;
        }
        return true;
    }

    void processEvent(JsonNode event) {
        String userId = event.path("source").path("userId").asText("");
        if (userId.isEmpty()) return;

        if (!config.isSenderAllowed(userId)) {
            log.debug("Dropping message from non-allowed LINE sender {}", userId);
            return;
        }

        ChannelMessage channelMessage = LineMessageMapper.mapEvent(event);
        if (channelMessage != null) {
            dispatchInbound(channelMessage);
        }
    }

    boolean verifySignature(String body, String signature) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(config.channelSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] hash = mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
            String computed = Base64.getEncoder().encodeToString(hash);
            // Constant-time: String.equals short-circuits on the first differing
            // character, which leaks how much of a guessed signature was correct.
            return WebhookSignatureUtil.constantTimeEquals(computed, signature);
        } catch (Exception e) {
            log.warn("Signature verification error: {}", e.getMessage());
            return false;
        }
    }

    private DeliveryResult sendReply(String replyToken, String text) throws Exception {
        String json = MAPPER.writeValueAsString(Map.of(
                "replyToken", replyToken,
                "messages", new Object[]{Map.of("type", "text", "text", text)}
        ));

        var request = HttpRequest.newBuilder()
                .uri(URI.create(LINE_API_BASE + "/message/reply"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + config.channelAccessToken())
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();

        var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() >= 200 && response.statusCode() < 300) {
            return new DeliveryResult.Success(UUID.randomUUID().toString());
        } else {
            return new DeliveryResult.Failure("line_api_error", "HTTP " + response.statusCode(), true);
        }
    }

    private DeliveryResult sendPush(String userId, String text) throws Exception {
        String json = MAPPER.writeValueAsString(Map.of(
                "to", userId,
                "messages", new Object[]{Map.of("type", "text", "text", text)}
        ));

        var request = HttpRequest.newBuilder()
                .uri(URI.create(LINE_API_BASE + "/message/push"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + config.channelAccessToken())
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();

        var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() >= 200 && response.statusCode() < 300) {
            return new DeliveryResult.Success(UUID.randomUUID().toString());
        } else {
            return new DeliveryResult.Failure("line_api_error", "HTTP " + response.statusCode(), true);
        }
    }
}
