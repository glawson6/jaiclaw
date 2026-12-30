package io.jaiclaw.channel.discord;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import io.jaiclaw.channel.AbstractChannelAdapter;
import io.jaiclaw.channel.ChannelMessage;
import io.jaiclaw.channel.util.Ed25519SignatureVerifier;
import io.jaiclaw.channel.DeliveryResult;
import io.jaiclaw.channel.chunking.PlatformLimits;
import io.jaiclaw.gateway.WebhookDispatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.net.http.WebSocket;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Discord channel adapter with two inbound modes:
 *
 * <p><b>Gateway WebSocket</b> (local dev): Connects to Discord Gateway for real-time events.
 * No public endpoint needed. Activated when {@code useGateway} is true.
 *
 * <p><b>Interactions webhook</b> (production): Receives interactions via POST /webhook/discord.
 * Activated when {@code useGateway} is false.
 *
 * <p>Outbound: Always sends via Discord REST API channels/{id}/messages.
 */
public class DiscordAdapter extends AbstractChannelAdapter {

    private static final Logger log = LoggerFactory.getLogger(DiscordAdapter.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String DISCORD_API_BASE = "https://discord.com/api/v10/";
    private static final int GATEWAY_VERSION = 10;

    /**
     * Maximum age of a signed interaction, in seconds. Discord signs the
     * timestamp precisely so a captured request cannot be replayed forever;
     * without an age check the signature proves origin but not freshness.
     * Matches the 5-minute window the Slack verifier in this repo enforces.
     */
    static final long MAX_TIMESTAMP_DRIFT_SECONDS = 300;

    private final DiscordConfig config;
    private volatile Clock clock = Clock.systemUTC();
    private final WebhookDispatcher webhookDispatcher;
    private final DiscordHttpClient httpClient;
    private final AtomicReference<WebSocket> gatewayWs = new AtomicReference<>();
    private final AtomicReference<String> sessionId = new AtomicReference<>();
    private final AtomicReference<Integer> lastSequence = new AtomicReference<>(null);
    private Thread gatewayReconnectThread;
    private ScheduledExecutorService heartbeatExecutor;

    public DiscordAdapter(DiscordConfig config, WebhookDispatcher webhookDispatcher) {
        this(config, webhookDispatcher, new RestClientDiscordHttpClient());
    }

    /**
     * Primary constructor — inject a {@link DiscordHttpClient}. Specs mock
     * this interface directly.
     */
    public DiscordAdapter(DiscordConfig config, WebhookDispatcher webhookDispatcher,
                          DiscordHttpClient httpClient) {
        super("discord", "Discord", PlatformLimits.DISCORD);
        this.config = config;
        this.webhookDispatcher = webhookDispatcher;
        this.httpClient = httpClient;
    }

    /**
     * Convenience constructor — wraps the given {@link RestClient} in the
     * default {@link RestClientDiscordHttpClient}.
     */
    public DiscordAdapter(DiscordConfig config, WebhookDispatcher webhookDispatcher,
                          RestClient restClient) {
        this(config, webhookDispatcher, new RestClientDiscordHttpClient(restClient));
    }

    /**
     * Legacy constructor kept for backward compatibility with 0.9.x adopters.
     *
     * @deprecated Since 1.0.0. Migrate to {@link #DiscordAdapter(DiscordConfig,
     *     WebhookDispatcher, DiscordHttpClient)} or {@link #DiscordAdapter(
     *     DiscordConfig, WebhookDispatcher, RestClient)}.
     */
    @Deprecated(since = "1.0.0", forRemoval = true)
    public DiscordAdapter(DiscordConfig config, WebhookDispatcher webhookDispatcher,
                          RestTemplate restTemplate) {
        this(config, webhookDispatcher, new RestClientDiscordHttpClient());
    }

    /** Injectable clock for the signature freshness check; tests only. */
    public void setClock(Clock clock) {
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    @Override
    protected void doStart() {
        if (config.useGateway()) {
            startGateway();
            log.info("Discord adapter started in GATEWAY mode (no public endpoint needed)");
        } else {
            // Refuse to expose an unverified interactions endpoint when
            // verification was asked for but cannot be performed. Slack and
            // Telegram silently skip verification on a blank secret; that is the
            // failure mode this check exists to avoid repeating.
            if (config.verifySignature() && !config.signatureVerifiable()) {
                throw new IllegalStateException(
                        "jaiclaw.channels.discord.verify-signature=true but no public-key is set. "
                                + "Set jaiclaw.channels.discord.public-key to the application "
                                + "public key from the Discord developer portal, set "
                                + "jaiclaw.channels.discord.use-gateway=true, or disable "
                                + "verification explicitly.");
            }
            if (!config.verifySignature()) {
                log.warn("Discord adapter started in WEBHOOK mode WITHOUT signature "
                        + "verification — the interactions endpoint accepts unsigned requests "
                        + "from any caller. Verification is on by default since 2.0.0; remove "
                        + "jaiclaw.channels.discord.verify-signature=false and set public-key to verify.");
            }
            webhookDispatcher.register("discord", this::handleWebhook);
            log.info("Discord adapter started in WEBHOOK mode (Interactions, signature "
                    + "verification {})", config.signatureVerifiable() ? "ON" : "OFF");
        }
    }

    @Override
    protected DeliveryResult doSend(ChannelMessage message) {
        try {
            String url = DISCORD_API_BASE + "channels/" + message.peerId() + "/messages";
            Map<String, Object> body = Map.of("content", message.content());

            JsonNode response = httpClient.postJson(url, config.botToken(), body);
            if (response != null) {
                String messageId = response.path("id").asText();
                return new DeliveryResult.Success(messageId);
            }
            return new DeliveryResult.Failure("discord_api_error",
                    "Discord response empty", true);
        } catch (Exception e) {
            log.error("Failed to send Discord message to channel {}", message.peerId(), e);
            return new DeliveryResult.Failure("send_failed", e.getMessage(), true);
        }
    }

    @Override
    protected void doStop() {
        if (heartbeatExecutor != null) {
            heartbeatExecutor.shutdownNow();
        }
        WebSocket ws = gatewayWs.getAndSet(null);
        if (ws != null) {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "shutting down");
        }
        if (gatewayReconnectThread != null) {
            gatewayReconnectThread.interrupt();
        }
    }

    // --- Gateway WebSocket mode ---

    private void startGateway() {
        gatewayReconnectThread = Thread.ofVirtual().name("discord-gateway").start(() -> {
            while (isRunning() || !Thread.currentThread().isInterrupted()) {
                try {
                    connectGateway();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    log.warn("Discord Gateway error (will reconnect): {}", e.getMessage());
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            log.info("Discord Gateway reconnect loop stopped");
        });
    }

    /** Fetches the Gateway URL and connects via WebSocket. */
    void connectGateway() throws Exception {
        String gatewayUrl = fetchGatewayUrl();
        if (gatewayUrl == null) {
            throw new IllegalStateException("Failed to obtain Discord Gateway URL");
        }

        String wsUrl = gatewayUrl + "?v=" + GATEWAY_VERSION + "&encoding=json";
        log.info("Connecting to Discord Gateway...");

        var latch = new java.util.concurrent.CountDownLatch(1);

        HttpClient client = HttpClient.newHttpClient();
        client.newWebSocketBuilder()
                .buildAsync(URI.create(wsUrl), new WebSocket.Listener() {

                    private final StringBuilder buffer = new StringBuilder();

                    @Override
                    public void onOpen(WebSocket webSocket) {
                        log.info("Discord Gateway WebSocket connected");
                        gatewayWs.set(webSocket);
                        webSocket.request(1);
                    }

                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        buffer.append(data);
                        if (last) {
                            String message = buffer.toString();
                            buffer.setLength(0);
                            handleGatewayMessage(message, webSocket);
                        }
                        webSocket.request(1);
                        return null;
                    }

                    @Override
                    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                        log.info("Discord Gateway disconnected: {} {}", statusCode, reason);
                        gatewayWs.set(null);
                        latch.countDown();
                        return null;
                    }

                    @Override
                    public void onError(WebSocket webSocket, Throwable error) {
                        log.warn("Discord Gateway WebSocket error: {}", error.getMessage());
                        gatewayWs.set(null);
                        latch.countDown();
                    }
                }).join();

        // Block until disconnected, then the reconnect loop retries
        latch.await();
    }

    /** Calls GET /gateway/bot to obtain the WebSocket URL. */
    String fetchGatewayUrl() {
        try {
            String url = DISCORD_API_BASE + "gateway/bot";
            JsonNode response = httpClient.getJson(url, config.botToken());
            if (response != null) {
                return response.path("url").asText();
            }
        } catch (Exception e) {
            log.error("Failed to fetch Discord Gateway URL: {}", e.getMessage());
        }
        return null;
    }

    /** Processes a Gateway dispatch message. */
    void handleGatewayMessage(String message, WebSocket ws) {
        try {
            JsonNode payload = MAPPER.readTree(message);
            int op = payload.path("op").asInt();

            // Update sequence number
            if (!payload.path("s").isNull()) {
                lastSequence.set(payload.path("s").asInt());
            }

            switch (op) {
                case 10 -> handleHello(payload, ws);      // HELLO
                case 11 -> { }                              // HEARTBEAT_ACK
                case 0 -> handleDispatch(payload);          // DISPATCH
                case 7 -> {                                 // RECONNECT
                    log.info("Discord Gateway requested reconnect");
                    ws.sendClose(4000, "reconnecting");
                }
                case 9 -> {                                 // INVALID_SESSION
                    log.info("Discord Gateway invalid session, re-identifying");
                    sessionId.set(null);
                    sendIdentify(ws);
                }
                default -> log.debug("Discord Gateway op={}", op);
            }
        } catch (Exception e) {
            log.error("Failed to process Discord Gateway message", e);
        }
    }

    /** Handles HELLO (op 10): starts heartbeat and sends IDENTIFY. */
    private void handleHello(JsonNode payload, WebSocket ws) {
        long heartbeatInterval = payload.path("d").path("heartbeat_interval").asLong();
        log.debug("Discord Gateway HELLO, heartbeat interval={}ms", heartbeatInterval);

        startHeartbeat(ws, heartbeatInterval);
        sendIdentify(ws);
    }

    /** Sends IDENTIFY (op 2) with bot token and intents. */
    private void sendIdentify(WebSocket ws) {
        try {
            // Intents: GUILDS (1) | GUILD_MESSAGES (512) | MESSAGE_CONTENT (32768) | DIRECT_MESSAGES (4096)
            int intents = 1 | 512 | 4096 | 32768;

            String identify = MAPPER.writeValueAsString(Map.of(
                    "op", 2,
                    "d", Map.of(
                            "token", config.botToken(),
                            "intents", intents,
                            "properties", Map.of(
                                    "os", "linux",
                                    "browser", "jaiclaw",
                                    "device", "jaiclaw"
                            )
                    )
            ));
            ws.sendText(identify, true);
            log.debug("Discord Gateway IDENTIFY sent");
        } catch (Exception e) {
            log.error("Failed to send Discord IDENTIFY", e);
        }
    }

    /** Starts the heartbeat scheduler. */
    private void startHeartbeat(WebSocket ws, long intervalMs) {
        if (heartbeatExecutor != null) {
            heartbeatExecutor.shutdownNow();
        }
        heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "discord-heartbeat");
            t.setDaemon(true);
            return t;
        });
        heartbeatExecutor.scheduleAtFixedRate(() -> {
            try {
                Integer seq = lastSequence.get();
                String heartbeat = seq != null
                        ? "{\"op\":1,\"d\":" + seq + "}"
                        : "{\"op\":1,\"d\":null}";
                ws.sendText(heartbeat, true);
            } catch (Exception e) {
                log.warn("Failed to send Discord heartbeat: {}", e.getMessage());
            }
        }, 0, intervalMs, TimeUnit.MILLISECONDS);
    }

    /** Handles DISPATCH (op 0) events. */
    private void handleDispatch(JsonNode payload) {
        String eventName = payload.path("t").asText();

        if ("READY".equals(eventName)) {
            sessionId.set(payload.path("d").path("session_id").asText());
            log.info("Discord Gateway READY, session={}", sessionId.get());
            return;
        }

        if ("MESSAGE_CREATE".equals(eventName)) {
            processMessageCreate(payload.path("d"));
        }
    }

    /** Processes a MESSAGE_CREATE event into a ChannelMessage. */
    private void processMessageCreate(JsonNode data) {
        // Ignore bot messages
        JsonNode author = data.path("author");
        if (author.path("bot").asBoolean(false)) {
            return;
        }

        String authorId = author.path("id").asText();
        if (!config.isSenderAllowed(authorId)) {
            log.debug("Dropping message from non-allowed Discord user {}", authorId);
            return;
        }

        String content = data.path("content").asText("");
        if (content.isBlank()) {
            return;
        }

        String channelIdValue = data.path("channel_id").asText();
        String guildId = data.path("guild_id").asText("");
        String messageId = data.path("id").asText();

        Map<String, Object> platformData = Map.of(
                "guild_id", guildId,
                "channel_id", channelIdValue,
                "message_id", messageId,
                "author_id", author.path("id").asText(),
                "sender_id", author.path("id").asText()
        );

        var channelMessage = ChannelMessage.inbound(
                messageId, "discord", guildId, channelIdValue, content, platformData);

        dispatchInbound(channelMessage);
    }

    // --- Webhook mode (Interactions) ---

    private ResponseEntity<String> handleWebhook(String body, Map<String, String> headers) {
        try {
            // Verify BEFORE parsing, and before answering the PING. Discord signs
            // every interaction including the setup PING, so an endpoint that
            // answers PING without verifying looks healthy in the developer
            // portal while accepting forged interactions from anyone who knows
            // the URL.
            if (config.verifySignature()) {
                if (!verifyInteractionSignature(body, headers)) {
                    log.warn("Discord interaction signature verification failed");
                    // 401 is what Discord expects for a bad signature; it is also
                    // what its setup check requires the endpoint to return.
                    return ResponseEntity.status(401).body("invalid request signature");
                }
            }

            JsonNode payload = MAPPER.readTree(body);
            int type = payload.path("type").asInt();

            // Type 1: PING — Discord verification
            if (type == 1) {
                return ResponseEntity.ok("{\"type\": 1}");
            }

            // Type 2: APPLICATION_COMMAND or Type 4: MESSAGE_COMPONENT
            if (payload.has("data")) {
                JsonNode data = payload.path("data");
                String content = data.has("content") ? data.path("content").asText() : "";
                String channelIdValue = payload.path("channel_id").asText();
                String guildId = payload.path("guild_id").asText();
                String interactionId = payload.path("id").asText();

                if (!content.isBlank()) {
                    // Interactions carry the invoking user under member.user (in a
                    // guild) or user (in a DM).
                    String invokerId = payload.path("member").path("user").path("id").asText("");
                    if (invokerId.isEmpty()) {
                        invokerId = payload.path("user").path("id").asText("");
                    }
                    Map<String, Object> platformData = Map.of(
                            "guild_id", guildId,
                            "channel_id", channelIdValue,
                            "interaction_id", interactionId,
                            "type", type,
                            "sender_id", invokerId
                    );

                    var channelMessage = ChannelMessage.inbound(
                            interactionId, "discord", guildId, channelIdValue, content, platformData);

                    dispatchInbound(channelMessage);
                }
            }

            return ResponseEntity.ok("");
        } catch (Exception e) {
            log.error("Failed to process Discord webhook", e);
            return ResponseEntity.ok("");
        }
    }

    /**
     * Verifies {@code X-Signature-Ed25519} over {@code timestamp + rawBody}.
     *
     * <p>Uses the raw body string as received. Re-serialising the parsed JSON
     * would reorder keys or change whitespace and invalidate every signature,
     * which is why verification happens before {@code readTree}.
     */
    private boolean verifyInteractionSignature(String body, Map<String, String> headers) {
        String signature = header(headers, "x-signature-ed25519");
        String timestamp = header(headers, "x-signature-timestamp");
        // A missing OR empty header is a refusal, never a reason to skip the check
        // (2.0.0, SEV-006 — the LINE adapter used to skip on an absent header).
        if (signature == null || signature.isBlank() || timestamp == null || timestamp.isBlank()) {
            log.warn("Discord interaction rejected: X-Signature-Ed25519 / X-Signature-Timestamp header missing or empty");
            return false;
        }
        if (!isFresh(timestamp)) {
            log.warn("Discord interaction timestamp {} is outside the {}s replay window",
                    timestamp, MAX_TIMESTAMP_DRIFT_SECONDS);
            return false;
        }
        return Ed25519SignatureVerifier.verify(config.publicKey(), signature, timestamp, body);
    }

    /**
     * Rejects a signed request whose timestamp is too far from now in either
     * direction. The signature covers the timestamp, so an attacker cannot
     * refresh a captured one without the private key.
     */
    private boolean isFresh(String timestamp) {
        long ts;
        try {
            ts = Long.parseLong(timestamp.strip());
        } catch (NumberFormatException e) {
            return false;
        }
        long now = clock.instant().getEpochSecond();
        return Math.abs(now - ts) <= MAX_TIMESTAMP_DRIFT_SECONDS;
    }

    /** Case-insensitive header lookup — HTTP header casing is not guaranteed. */
    private static String header(Map<String, String> headers, String name) {
        if (headers == null) return null;
        String direct = headers.get(name);
        if (direct != null) return direct;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) {
                return e.getValue();
            }
        }
        return null;
    }
}
