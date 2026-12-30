package io.jaiclaw.config;

import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

public record ChannelsProperties(
        TelegramProperties telegram,
        EmailProperties email,
        SmsProperties sms,
        SlackProperties slack,
        DiscordProperties discord,
        SignalProperties signal,
        TeamsProperties teams,
        LineProperties line,
        MatrixProperties matrix,
        GoogleChatProperties googleChat
) {
    public static final ChannelsProperties DEFAULT = new ChannelsProperties(
            TelegramProperties.DEFAULT,
            EmailProperties.DEFAULT,
            SmsProperties.DEFAULT,
            SlackProperties.DEFAULT,
            DiscordProperties.DEFAULT,
            SignalProperties.DEFAULT,
            TeamsProperties.DEFAULT,
            LineProperties.DEFAULT,
            MatrixProperties.DEFAULT,
            GoogleChatProperties.DEFAULT
    );

    public ChannelsProperties {
        if (telegram == null) telegram = TelegramProperties.DEFAULT;
        if (email == null) email = EmailProperties.DEFAULT;
        if (sms == null) sms = SmsProperties.DEFAULT;
        if (slack == null) slack = SlackProperties.DEFAULT;
        if (discord == null) discord = DiscordProperties.DEFAULT;
        if (signal == null) signal = SignalProperties.DEFAULT;
        if (teams == null) teams = TeamsProperties.DEFAULT;
        if (line == null) line = LineProperties.DEFAULT;
        if (matrix == null) matrix = MatrixProperties.DEFAULT;
        if (googleChat == null) googleChat = GoogleChatProperties.DEFAULT;
    }

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private TelegramProperties telegram;
        private EmailProperties email;
        private SmsProperties sms;
        private SlackProperties slack;
        private DiscordProperties discord;
        private SignalProperties signal;
        private TeamsProperties teams;
        private LineProperties line;
        private MatrixProperties matrix;
        private GoogleChatProperties googleChat;

        public Builder telegram(TelegramProperties telegram) { this.telegram = telegram; return this; }
        public Builder email(EmailProperties email) { this.email = email; return this; }
        public Builder sms(SmsProperties sms) { this.sms = sms; return this; }
        public Builder slack(SlackProperties slack) { this.slack = slack; return this; }
        public Builder discord(DiscordProperties discord) { this.discord = discord; return this; }
        public Builder signal(SignalProperties signal) { this.signal = signal; return this; }
        public Builder teams(TeamsProperties teams) { this.teams = teams; return this; }
        public Builder line(LineProperties line) { this.line = line; return this; }
        public Builder matrix(MatrixProperties matrix) { this.matrix = matrix; return this; }
        public Builder googleChat(GoogleChatProperties googleChat) { this.googleChat = googleChat; return this; }

        public ChannelsProperties build() {
            return new ChannelsProperties(telegram, email, sms, slack, discord, signal, teams,
                    line, matrix, googleChat);
        }
    }

    public record TelegramProperties(
            boolean enabled,
            String botToken,
            String webhookUrl,
            String allowedUsers,
            int pollingTimeoutSeconds,
            // On by default (2.0.0, SEV-006): /webhook/** is permitAll, so the secret
            // token is the only thing authenticating Telegram. Webhook mode (webhook-url
            // set) with no webhook-secret-token fails startup; polling mode needs none.
            @DefaultValue("true") boolean verifyWebhook,
            String webhookSecretToken,
            // On by default: the account id goes into every session key, and session keys
            // are logged at INFO. Unmasked, that writes the bot token into the logs.
            @DefaultValue("true") boolean maskBotToken,
            int rateLimit,
            String httpClient,
            String pollingStrategy,
            String apiBaseUrl
    ) {
        public static final TelegramProperties DEFAULT = new TelegramProperties(
                false, null, null, null, 30, true, null, true, 10, "jdk", "native",
                "https://api.telegram.org"
        );

        /** Webhook mode — Telegram pushes updates to {@code webhook-url}; otherwise long polling. */
        public boolean webhookMode() {
            return webhookUrl != null && !webhookUrl.isBlank();
        }

        /** Default long-poll timeout for {@code getUpdates}, in seconds. */
        public static final int DEFAULT_POLLING_TIMEOUT_SECONDS = 30;
        /** Default per-user inbound limit, in messages per minute. */
        public static final int DEFAULT_RATE_LIMIT = 10;
        public static final String DEFAULT_HTTP_CLIENT = "jdk";
        public static final String DEFAULT_POLLING_STRATEGY = "native";
        /** Default Bot API root; override to target a local Bot API server or a test stub. */
        public static final String DEFAULT_API_BASE_URL = "https://api.telegram.org";

        /**
         * Normalizes omitted properties. Spring Boot's record binder passes
         * {@code 0} / {@code null} for anything not set in YAML, so a config of
         * just {@code enabled} + {@code bot-token} must still yield a working
         * adapter (a {@code 0} rate limit would reject every message, a {@code 0}
         * polling timeout would busy-poll Telegram).
         *
         * <p>{@code @ConstructorBinding} pins the binder to this canonical constructor; the
         * 11-arg overload below exists only for source compatibility with callers written
         * before {@code apiBaseUrl} was added.
         */
        @ConstructorBinding
        public TelegramProperties {
            if (pollingTimeoutSeconds <= 0) pollingTimeoutSeconds = DEFAULT_POLLING_TIMEOUT_SECONDS;
            if (rateLimit <= 0) rateLimit = DEFAULT_RATE_LIMIT;
            if (httpClient == null || httpClient.isBlank()) httpClient = DEFAULT_HTTP_CLIENT;
            if (pollingStrategy == null || pollingStrategy.isBlank()) pollingStrategy = DEFAULT_POLLING_STRATEGY;
            if (apiBaseUrl == null || apiBaseUrl.isBlank()) {
                apiBaseUrl = DEFAULT_API_BASE_URL;
            } else {
                apiBaseUrl = apiBaseUrl.strip();
                while (apiBaseUrl.endsWith("/")) apiBaseUrl = apiBaseUrl.substring(0, apiBaseUrl.length() - 1);
                if (apiBaseUrl.isEmpty()) apiBaseUrl = DEFAULT_API_BASE_URL;
            }
        }

        /** Source-compatible pre-{@code apiBaseUrl} constructor (uses {@link #DEFAULT_API_BASE_URL}). */
        @SuppressWarnings("unused")
        private TelegramProperties(boolean enabled, String botToken, String webhookUrl, String allowedUsers,
                                  int pollingTimeoutSeconds, boolean verifyWebhook, String webhookSecretToken,
                                  boolean maskBotToken, int rateLimit, String httpClient, String pollingStrategy) {
            this(enabled, botToken, webhookUrl, allowedUsers, pollingTimeoutSeconds, verifyWebhook,
                    webhookSecretToken, maskBotToken, rateLimit, httpClient, pollingStrategy, null);
        }

        public Set<String> allowedUserIds() {
            if (allowedUsers == null || allowedUsers.isBlank()) return Set.of();
            return Arrays.stream(allowedUsers.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toUnmodifiableSet());
        }

        public static Builder builder() { return new Builder(); }

        public static final class Builder {
            private boolean enabled;
            private String botToken;
            private String webhookUrl;
            private String allowedUsers;
            private int pollingTimeoutSeconds;
            private boolean verifyWebhook = true;
            private String webhookSecretToken;
            private boolean maskBotToken = true;
            private int rateLimit = 10;
            private String httpClient = "jdk";
            private String pollingStrategy = "native";
            private String apiBaseUrl;

            public Builder enabled(boolean enabled) { this.enabled = enabled; return this; }
            public Builder botToken(String botToken) { this.botToken = botToken; return this; }
            public Builder webhookUrl(String webhookUrl) { this.webhookUrl = webhookUrl; return this; }
            public Builder allowedUsers(String allowedUsers) { this.allowedUsers = allowedUsers; return this; }
            public Builder pollingTimeoutSeconds(int pollingTimeoutSeconds) { this.pollingTimeoutSeconds = pollingTimeoutSeconds; return this; }
            public Builder verifyWebhook(boolean verifyWebhook) { this.verifyWebhook = verifyWebhook; return this; }
            public Builder webhookSecretToken(String webhookSecretToken) { this.webhookSecretToken = webhookSecretToken; return this; }
            public Builder maskBotToken(boolean maskBotToken) { this.maskBotToken = maskBotToken; return this; }
            public Builder rateLimit(int rateLimit) { this.rateLimit = rateLimit; return this; }
            public Builder httpClient(String httpClient) { this.httpClient = httpClient; return this; }
            public Builder pollingStrategy(String pollingStrategy) { this.pollingStrategy = pollingStrategy; return this; }
            public Builder apiBaseUrl(String apiBaseUrl) { this.apiBaseUrl = apiBaseUrl; return this; }

            public TelegramProperties build() {
                return new TelegramProperties(enabled, botToken, webhookUrl, allowedUsers,
                        pollingTimeoutSeconds, verifyWebhook, webhookSecretToken, maskBotToken,
                        rateLimit, httpClient, pollingStrategy, apiBaseUrl);
            }
        }
    }

    public record EmailProperties(
            boolean enabled,
            String provider,
            String imapHost,
            int imapPort,
            String smtpHost,
            int smtpPort,
            String username,
            String password,
            int pollInterval,
            String allowedSenders
    ) {
        public static final EmailProperties DEFAULT = new EmailProperties(
                false, "imap", null, 993, null, 587, null, null, 60, null
        );

        public static final String DEFAULT_PROVIDER = "imap";
        public static final int DEFAULT_IMAP_PORT = 993;
        public static final int DEFAULT_SMTP_PORT = 587;
        /** Default IMAP polling interval, in seconds. */
        public static final int DEFAULT_POLL_INTERVAL = 60;

        /** Normalizes omitted properties (the binder passes {@code 0} / {@code null}). */
        public EmailProperties {
            if (provider == null || provider.isBlank()) provider = DEFAULT_PROVIDER;
            if (imapPort <= 0) imapPort = DEFAULT_IMAP_PORT;
            if (smtpPort <= 0) smtpPort = DEFAULT_SMTP_PORT;
            if (pollInterval <= 0) pollInterval = DEFAULT_POLL_INTERVAL;
        }

        public Set<String> allowedSenderIds() {
            if (allowedSenders == null || allowedSenders.isBlank()) return Set.of();
            return Arrays.stream(allowedSenders.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toUnmodifiableSet());
        }

        public static Builder builder() { return new Builder(); }

        public static final class Builder {
            private boolean enabled;
            private String provider;
            private String imapHost;
            private int imapPort;
            private String smtpHost;
            private int smtpPort;
            private String username;
            private String password;
            private int pollInterval;
            private String allowedSenders;

            public Builder enabled(boolean enabled) { this.enabled = enabled; return this; }
            public Builder provider(String provider) { this.provider = provider; return this; }
            public Builder imapHost(String imapHost) { this.imapHost = imapHost; return this; }
            public Builder imapPort(int imapPort) { this.imapPort = imapPort; return this; }
            public Builder smtpHost(String smtpHost) { this.smtpHost = smtpHost; return this; }
            public Builder smtpPort(int smtpPort) { this.smtpPort = smtpPort; return this; }
            public Builder username(String username) { this.username = username; return this; }
            public Builder password(String password) { this.password = password; return this; }
            public Builder pollInterval(int pollInterval) { this.pollInterval = pollInterval; return this; }
            public Builder allowedSenders(String allowedSenders) { this.allowedSenders = allowedSenders; return this; }

            public EmailProperties build() {
                return new EmailProperties(enabled, provider, imapHost, imapPort, smtpHost,
                        smtpPort, username, password, pollInterval, allowedSenders);
            }
        }
    }

    public record SmsProperties(
            boolean enabled,
            String accountSid,
            String authToken,
            String fromNumber,
            String webhookPath,
            String allowedSenders
    ) {
        public static final SmsProperties DEFAULT = new SmsProperties(
                false, null, null, null, "/webhooks/sms", null
        );

        public static final String DEFAULT_WEBHOOK_PATH = "/webhooks/sms";

        /** Normalizes omitted properties (the binder passes {@code null}). */
        public SmsProperties {
            if (webhookPath == null || webhookPath.isBlank()) webhookPath = DEFAULT_WEBHOOK_PATH;
        }

        public Set<String> allowedSenderIds() {
            if (allowedSenders == null || allowedSenders.isBlank()) return Set.of();
            return Arrays.stream(allowedSenders.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toUnmodifiableSet());
        }

        public static Builder builder() { return new Builder(); }

        public static final class Builder {
            private boolean enabled;
            private String accountSid;
            private String authToken;
            private String fromNumber;
            private String webhookPath;
            private String allowedSenders;

            public Builder enabled(boolean enabled) { this.enabled = enabled; return this; }
            public Builder accountSid(String accountSid) { this.accountSid = accountSid; return this; }
            public Builder authToken(String authToken) { this.authToken = authToken; return this; }
            public Builder fromNumber(String fromNumber) { this.fromNumber = fromNumber; return this; }
            public Builder webhookPath(String webhookPath) { this.webhookPath = webhookPath; return this; }
            public Builder allowedSenders(String allowedSenders) { this.allowedSenders = allowedSenders; return this; }

            public SmsProperties build() {
                return new SmsProperties(enabled, accountSid, authToken, fromNumber, webhookPath, allowedSenders);
            }
        }
    }

    public record SlackProperties(
            boolean enabled,
            String botToken,
            String signingSecret,
            String appToken,
            String allowedSenders,
            // On by default (2.0.0, SEV-006): /webhook/** is permitAll, so the signing
            // secret is the only thing authenticating Slack. Events API mode (no app-token)
            // with no signing-secret fails startup; Socket Mode needs none.
            @DefaultValue("true") boolean verifySignature
    ) {
        public static final SlackProperties DEFAULT = new SlackProperties(
                false, null, null, null, null, true
        );

        /** Events API webhook mode — no Socket Mode {@code app-token} configured. */
        public boolean webhookMode() {
            return appToken == null || appToken.isBlank();
        }

        public Set<String> allowedSenderIds() {
            if (allowedSenders == null || allowedSenders.isBlank()) return Set.of();
            return Arrays.stream(allowedSenders.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toUnmodifiableSet());
        }

        public static Builder builder() { return new Builder(); }

        public static final class Builder {
            private boolean enabled;
            private String botToken;
            private String signingSecret;
            private String appToken;
            private String allowedSenders;
            private boolean verifySignature = true;

            public Builder enabled(boolean enabled) { this.enabled = enabled; return this; }
            public Builder botToken(String botToken) { this.botToken = botToken; return this; }
            public Builder signingSecret(String signingSecret) { this.signingSecret = signingSecret; return this; }
            public Builder appToken(String appToken) { this.appToken = appToken; return this; }
            public Builder allowedSenders(String allowedSenders) { this.allowedSenders = allowedSenders; return this; }
            public Builder verifySignature(boolean verifySignature) { this.verifySignature = verifySignature; return this; }

            public SlackProperties build() {
                return new SlackProperties(enabled, botToken, signingSecret, appToken, allowedSenders, verifySignature);
            }
        }
    }

    /**
     * @param publicKey      Discord application public key (64 hex chars, from the
     *                       developer portal) used to verify Ed25519 interaction
     *                       signatures. Not a secret — it is a public key.
     * @param verifySignature verify {@code X-Signature-Ed25519} on inbound webhooks.
     *                       Default false to match the other channels' opt-in shape;
     *                       turn it on via the {@code security-hardened} profile or
     *                       explicitly. Webhook-mode deployments should always set it.
     */
    public record DiscordProperties(
            boolean enabled,
            String botToken,
            String applicationId,
            boolean useGateway,
            String allowedSenders,
            String publicKey,
            // On by default (2.0.0, SEV-006): /webhook/** is permitAll, so the Ed25519
            // signature is the only thing authenticating Discord Interactions. Interactions
            // webhook mode (use-gateway=false) with no public-key fails startup; Gateway
            // WebSocket mode receives no webhooks and needs none.
            @DefaultValue("true") boolean verifySignature
    ) {
        public static final DiscordProperties DEFAULT = new DiscordProperties(
                false, null, null, false, null, null, true
        );

        /** Interactions webhook mode — Discord POSTs to {@code /webhook/discord}; otherwise Gateway WebSocket. */
        public boolean webhookMode() {
            return !useGateway;
        }

        public Set<String> allowedSenderIds() {
            if (allowedSenders == null || allowedSenders.isBlank()) return Set.of();
            return Arrays.stream(allowedSenders.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toUnmodifiableSet());
        }

        public static Builder builder() { return new Builder(); }

        public static final class Builder {
            private boolean enabled;
            private String botToken;
            private String applicationId;
            private boolean useGateway;
            private String allowedSenders;
            private String publicKey;
            private boolean verifySignature = true;

            public Builder enabled(boolean enabled) { this.enabled = enabled; return this; }
            public Builder botToken(String botToken) { this.botToken = botToken; return this; }
            public Builder applicationId(String applicationId) { this.applicationId = applicationId; return this; }
            public Builder useGateway(boolean useGateway) { this.useGateway = useGateway; return this; }
            public Builder allowedSenders(String allowedSenders) { this.allowedSenders = allowedSenders; return this; }
            public Builder publicKey(String publicKey) { this.publicKey = publicKey; return this; }
            public Builder verifySignature(boolean verifySignature) { this.verifySignature = verifySignature; return this; }

            public DiscordProperties build() {
                return new DiscordProperties(enabled, botToken, applicationId, useGateway,
                        allowedSenders, publicKey, verifySignature);
            }
        }
    }

    public record SignalProperties(
            boolean enabled,
            String mode,
            String apiUrl,
            String phoneNumber,
            int pollIntervalSeconds,
            String cliCommand,
            int tcpPort,
            String allowedSenders
    ) {
        public static final SignalProperties DEFAULT = new SignalProperties(
                false, "http-client", null, null, 2, "signal-cli", 7583, null
        );

        public static final String DEFAULT_MODE = "http-client";
        public static final int DEFAULT_POLL_INTERVAL_SECONDS = 2;
        public static final String DEFAULT_CLI_COMMAND = "signal-cli";
        public static final int DEFAULT_TCP_PORT = 7583;

        /** Normalizes omitted properties (the binder passes {@code 0} / {@code null}). */
        public SignalProperties {
            if (mode == null || mode.isBlank()) mode = DEFAULT_MODE;
            if (pollIntervalSeconds <= 0) pollIntervalSeconds = DEFAULT_POLL_INTERVAL_SECONDS;
            if (cliCommand == null || cliCommand.isBlank()) cliCommand = DEFAULT_CLI_COMMAND;
            if (tcpPort <= 0) tcpPort = DEFAULT_TCP_PORT;
        }

        public Set<String> allowedSenderIds() {
            if (allowedSenders == null || allowedSenders.isBlank()) return Set.of();
            return Arrays.stream(allowedSenders.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toUnmodifiableSet());
        }

        public static Builder builder() { return new Builder(); }

        public static final class Builder {
            private boolean enabled;
            private String mode;
            private String apiUrl;
            private String phoneNumber;
            private int pollIntervalSeconds;
            private String cliCommand;
            private int tcpPort;
            private String allowedSenders;

            public Builder enabled(boolean enabled) { this.enabled = enabled; return this; }
            public Builder mode(String mode) { this.mode = mode; return this; }
            public Builder apiUrl(String apiUrl) { this.apiUrl = apiUrl; return this; }
            public Builder phoneNumber(String phoneNumber) { this.phoneNumber = phoneNumber; return this; }
            public Builder pollIntervalSeconds(int pollIntervalSeconds) { this.pollIntervalSeconds = pollIntervalSeconds; return this; }
            public Builder cliCommand(String cliCommand) { this.cliCommand = cliCommand; return this; }
            public Builder tcpPort(int tcpPort) { this.tcpPort = tcpPort; return this; }
            public Builder allowedSenders(String allowedSenders) { this.allowedSenders = allowedSenders; return this; }

            public SignalProperties build() {
                return new SignalProperties(enabled, mode, apiUrl, phoneNumber, pollIntervalSeconds,
                        cliCommand, tcpPort, allowedSenders);
            }
        }
    }

    public record TeamsProperties(
            boolean enabled,
            String appId,
            String appSecret,
            String tenantId,
            boolean skipJwtValidation,
            String allowedSenders
    ) {
        public static final TeamsProperties DEFAULT = new TeamsProperties(
                false, null, null, null, false, null
        );

        public Set<String> allowedSenderIds() {
            if (allowedSenders == null || allowedSenders.isBlank()) return Set.of();
            return Arrays.stream(allowedSenders.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toUnmodifiableSet());
        }

        public static Builder builder() { return new Builder(); }

        public static final class Builder {
            private boolean enabled;
            private String appId;
            private String appSecret;
            private String tenantId;
            private boolean skipJwtValidation;
            private String allowedSenders;

            public Builder enabled(boolean enabled) { this.enabled = enabled; return this; }
            public Builder appId(String appId) { this.appId = appId; return this; }
            public Builder appSecret(String appSecret) { this.appSecret = appSecret; return this; }
            public Builder tenantId(String tenantId) { this.tenantId = tenantId; return this; }
            public Builder skipJwtValidation(boolean skipJwtValidation) { this.skipJwtValidation = skipJwtValidation; return this; }
            public Builder allowedSenders(String allowedSenders) { this.allowedSenders = allowedSenders; return this; }

            public TeamsProperties build() {
                return new TeamsProperties(enabled, appId, appSecret, tenantId, skipJwtValidation, allowedSenders);
            }
        }
    }

    public record LineProperties(
            boolean enabled,
            String channelAccessToken,
            String channelSecret,
            String allowedSenders,
            // On by default (2.0.0, SEV-006/SEV-030): LINE is webhook-only, so an enabled
            // LINE channel with no channel-secret fails startup, and a request without an
            // X-Line-Signature header is refused instead of skipping verification.
            @DefaultValue("true") boolean verifySignature
    ) {
        public static final LineProperties DEFAULT = new LineProperties(
                false, null, null, null, true
        );

        public Set<String> allowedSenderIds() {
            if (allowedSenders == null || allowedSenders.isBlank()) return Set.of();
            return Arrays.stream(allowedSenders.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toUnmodifiableSet());
        }

        public static Builder builder() { return new Builder(); }

        public static final class Builder {
            private boolean enabled;
            private String channelAccessToken;
            private String channelSecret;
            private String allowedSenders;
            private boolean verifySignature = true;

            public Builder enabled(boolean enabled) { this.enabled = enabled; return this; }
            public Builder channelAccessToken(String channelAccessToken) { this.channelAccessToken = channelAccessToken; return this; }
            public Builder channelSecret(String channelSecret) { this.channelSecret = channelSecret; return this; }
            public Builder allowedSenders(String allowedSenders) { this.allowedSenders = allowedSenders; return this; }
            public Builder verifySignature(boolean verifySignature) { this.verifySignature = verifySignature; return this; }

            public LineProperties build() {
                return new LineProperties(enabled, channelAccessToken, channelSecret, allowedSenders, verifySignature);
            }
        }
    }

    public record MatrixProperties(
            boolean enabled,
            String homeserverUrl,
            String accessToken,
            String userId,
            int syncTimeoutMs,
            String allowedSenders
    ) {
        public static final MatrixProperties DEFAULT = new MatrixProperties(
                false, null, null, null, 30000, null
        );

        /** Default long-poll timeout for {@code /sync}, in milliseconds. */
        public static final int DEFAULT_SYNC_TIMEOUT_MS = 30000;

        /** Normalizes omitted properties (the binder passes {@code 0}). */
        public MatrixProperties {
            if (syncTimeoutMs <= 0) syncTimeoutMs = DEFAULT_SYNC_TIMEOUT_MS;
        }

        public Set<String> allowedSenderIds() {
            if (allowedSenders == null || allowedSenders.isBlank()) return Set.of();
            return Arrays.stream(allowedSenders.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toUnmodifiableSet());
        }

        public static Builder builder() { return new Builder(); }

        public static final class Builder {
            private boolean enabled;
            private String homeserverUrl;
            private String accessToken;
            private String userId;
            private int syncTimeoutMs = 30000;
            private String allowedSenders;

            public Builder enabled(boolean enabled) { this.enabled = enabled; return this; }
            public Builder homeserverUrl(String homeserverUrl) { this.homeserverUrl = homeserverUrl; return this; }
            public Builder accessToken(String accessToken) { this.accessToken = accessToken; return this; }
            public Builder userId(String userId) { this.userId = userId; return this; }
            public Builder syncTimeoutMs(int syncTimeoutMs) { this.syncTimeoutMs = syncTimeoutMs; return this; }
            public Builder allowedSenders(String allowedSenders) { this.allowedSenders = allowedSenders; return this; }

            public MatrixProperties build() {
                return new MatrixProperties(enabled, homeserverUrl, accessToken, userId, syncTimeoutMs, allowedSenders);
            }
        }
    }

    public record GoogleChatProperties(
            boolean enabled,
            String projectId,
            String serviceAccountKeyPath,
            String webhookPath,
            String allowedSenders
    ) {
        public static final GoogleChatProperties DEFAULT = new GoogleChatProperties(
                false, null, null, "/webhooks/googlechat", null
        );

        public static final String DEFAULT_WEBHOOK_PATH = "/webhooks/googlechat";

        /** Normalizes omitted properties (the binder passes {@code null}). */
        public GoogleChatProperties {
            if (webhookPath == null || webhookPath.isBlank()) webhookPath = DEFAULT_WEBHOOK_PATH;
        }

        public Set<String> allowedSenderIds() {
            if (allowedSenders == null || allowedSenders.isBlank()) return Set.of();
            return Arrays.stream(allowedSenders.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toUnmodifiableSet());
        }

        public static Builder builder() { return new Builder(); }

        public static final class Builder {
            private boolean enabled;
            private String projectId;
            private String serviceAccountKeyPath;
            private String webhookPath = "/webhooks/googlechat";
            private String allowedSenders;

            public Builder enabled(boolean enabled) { this.enabled = enabled; return this; }
            public Builder projectId(String projectId) { this.projectId = projectId; return this; }
            public Builder serviceAccountKeyPath(String serviceAccountKeyPath) { this.serviceAccountKeyPath = serviceAccountKeyPath; return this; }
            public Builder webhookPath(String webhookPath) { this.webhookPath = webhookPath; return this; }
            public Builder allowedSenders(String allowedSenders) { this.allowedSenders = allowedSenders; return this; }

            public GoogleChatProperties build() {
                return new GoogleChatProperties(enabled, projectId, serviceAccountKeyPath, webhookPath, allowedSenders);
            }
        }
    }
}
