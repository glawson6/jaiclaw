package io.jaiclaw.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;

/**
 * Logs the active security mode at startup so operators know the gateway's auth posture.
 */
public class SecurityModeLogger implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(SecurityModeLogger.class);

    private final JaiClawSecurityProperties properties;
    private final ApiKeyProvider apiKeyProvider;

    public SecurityModeLogger(JaiClawSecurityProperties properties, ApiKeyProvider apiKeyProvider) {
        this.properties = properties;
        this.apiKeyProvider = apiKeyProvider;
    }

    @Override
    public void afterSingletonsInstantiated() {
        String mode = properties.mode();

        switch (mode) {
            case "api-key" -> logApiKeyMode();
            case "jwt" -> log.info("Security mode: jwt — JWT authentication enabled");
            case "none" -> logNoneMode();
            default -> log.warn("Unknown security mode '{}' — defaulting to permissive", mode);
        }
    }

    private void logApiKeyMode() {
        if (apiKeyProvider == null) {
            log.warn("Security mode: api-key — but no ApiKeyProvider bean found");
            return;
        }
        String source = apiKeyProvider.getSource();
        if ("property".equals(source)) {
            log.info("Security mode: api-key — API key: {} (source: property)",
                    apiKeyProvider.getMaskedKey());
        } else {
            // Tell the operator where to find the key without printing it.
            log.info("Security mode: api-key — API key: {} (source: {}, file: {}). Send it as the "
                            + "X-API-Key header; set jaiclaw.security.api-key (or api-keys[]) to "
                            + "choose your own.",
                    apiKeyProvider.getMaskedKey(), source, apiKeyProvider.getKeyFilePath());
        }
    }

    private void logNoneMode() {
        log.warn("");
        log.warn("╔══════════════════════════════════════════════════════════════════╗");
        log.warn("║  WARNING: jaiclaw.security.mode=none — authentication DISABLED   ║");
        log.warn("║  Every endpoint (/api, /mcp, actuator) is public. Local demos   ║");
        log.warn("║  only; refused when jaiclaw.security.production=true.           ║");
        log.warn("║  Use jaiclaw.security.mode=api-key (the default), jwt or oidc.   ║");
        log.warn("╚══════════════════════════════════════════════════════════════════╝");
        log.warn("");
    }
}
