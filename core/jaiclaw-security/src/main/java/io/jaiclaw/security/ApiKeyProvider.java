package io.jaiclaw.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.SecureRandom;
import java.util.EnumSet;

/**
 * Manages the API key lifecycle: resolves an explicit key, reads from a file, or
 * auto-generates one and persists it to disk.
 * <p>
 * Key format: {@code jaiclaw_ak_} followed by 32 hex characters (43 chars total).
 *
 * <p>0.8.0 P3.5: the pre-0.8.0 fallback accepting keys with the legacy
 * {@code jclaw_ak_} prefix was removed as part of the naming
 * consolidation. Operators upgrading from 0.7.x with a stored
 * {@code jclaw_ak_...} key must regenerate (delete the key file and
 * restart, or supply a new key via {@code jaiclaw.security.api-key}).
 * See {@code docs/MIGRATION-0.8.md} § P3.5.
 */
public class ApiKeyProvider {

    private static final Logger log = LoggerFactory.getLogger(ApiKeyProvider.class);
    private static final String KEY_PREFIX = "jaiclaw_ak_";

    private final String resolvedKey;
    private final String source;
    private final String keyFilePath;

    public ApiKeyProvider(String explicitKey, String keyFilePath) {
        this.keyFilePath = keyFilePath;
        if (explicitKey != null && !explicitKey.isBlank()) {
            this.resolvedKey = explicitKey.trim();
            this.source = "property";
            log.debug("API key resolved from explicit property");
        } else {
            Path keyFile = Path.of(keyFilePath);
            String fileKey = readKeyFromFile(keyFile);
            if (fileKey != null) {
                this.resolvedKey = fileKey;
                this.source = "file";
                log.debug("API key resolved from file: {}", keyFile);
            } else {
                this.resolvedKey = generateKey();
                this.source = "generated";
                writeKeyToFile(keyFile, this.resolvedKey);
                log.debug("API key auto-generated and saved to: {}", keyFile);
            }
        }
    }

    public String getResolvedKey() {
        return resolvedKey;
    }

    public String getSource() {
        return source;
    }

    /**
     * The key file consulted when no explicit key is configured ({@code jaiclaw.security.api-key-file},
     * default {@code ~/.jaiclaw/api-key}). A generated key is written here.
     */
    public String getKeyFilePath() {
        return keyFilePath;
    }

    /**
     * Returns the key with the first portion masked for safe display in logs.
     * Shows only the last 8 characters.
     */
    public String getMaskedKey() {
        if (resolvedKey.length() <= 8) {
            return "********";
        }
        return "*".repeat(resolvedKey.length() - 8) + resolvedKey.substring(resolvedKey.length() - 8);
    }

    static String generateKey() {
        SecureRandom random = new SecureRandom();
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        StringBuilder hex = new StringBuilder(KEY_PREFIX);
        for (byte b : bytes) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }

    private static String readKeyFromFile(Path keyFile) {
        if (!Files.isRegularFile(keyFile)) {
            return null;
        }
        try {
            String content = Files.readString(keyFile).trim();
            return content.isEmpty() ? null : content;
        } catch (IOException e) {
            log.warn("Could not read API key file {}: {}", keyFile, e.getMessage());
            return null;
        }
    }

    private static void writeKeyToFile(Path keyFile, String key) {
        try {
            Files.createDirectories(keyFile.getParent());
            Files.writeString(keyFile, key + System.lineSeparator());
            restrictToOwner(keyFile);
        } catch (IOException e) {
            log.warn("Could not write API key to {}: {}", keyFile, e.getMessage());
        }
    }

    /** Best effort: owner read/write only (0600) on POSIX file systems. */
    private static void restrictToOwner(Path keyFile) {
        try {
            Files.setPosixFilePermissions(keyFile,
                    EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException | IOException e) {
            log.debug("Could not restrict permissions on {}: {}", keyFile, e.getMessage());
        }
    }
}
