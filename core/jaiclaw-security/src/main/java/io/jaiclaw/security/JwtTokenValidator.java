package io.jaiclaw.security;

import io.jaiclaw.core.tenant.DefaultTenantContext;
import io.jaiclaw.core.tenant.TenantContext;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Validates JWT tokens and extracts tenant context and roles from claims.
 */
public class JwtTokenValidator {

    private static final Logger log = LoggerFactory.getLogger(JwtTokenValidator.class);

    /**
     * Largest token accepted. Real HMAC-signed JWTs are a few hundred bytes; the cap keeps
     * an oversized header or payload from reaching the parser.
     */
    static final int MAX_TOKEN_LENGTH = 16 * 1024;

    private final SecretKey signingKey;
    private final String tenantClaim;
    private final String roleClaim;
    private final String expectedIssuer;

    public JwtTokenValidator(String secret, String issuer, String tenantClaim, String roleClaim) {
        this.signingKey = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.expectedIssuer = issuer;
        this.tenantClaim = tenantClaim;
        this.roleClaim = roleClaim;
    }

    /**
     * Validate the token and extract claims. Returns empty if validation fails.
     */
    public Optional<ValidatedToken> validate(String token) {
        if (!isPlainCompactJws(token)) {
            log.debug("JWT rejected before parsing: not an uncompressed compact JWS within {} chars",
                    MAX_TOKEN_LENGTH);
            return Optional.empty();
        }
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(signingKey)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            // Check issuer if configured
            if (expectedIssuer != null && !expectedIssuer.equals(claims.getIssuer())) {
                log.debug("JWT issuer mismatch: expected={}, actual={}", expectedIssuer, claims.getIssuer());
                return Optional.empty();
            }

            // Extract tenant
            String tenantId = claims.get(tenantClaim, String.class);
            if (tenantId == null) {
                // Fall back to "programId"
                tenantId = claims.get("programId", String.class);
            }
            if (tenantId == null || tenantId.isBlank()) {
                log.debug("JWT missing tenant claim: {}", tenantClaim);
                return Optional.empty();
            }

            String tenantName = claims.get("tenantName", String.class);
            if (tenantName == null) tenantName = tenantId;

            // Extract roles
            List<String> roles = extractRoles(claims);

            // Build metadata from additional claims
            Map<String, Object> metadata = new HashMap<>();
            String subject = claims.getSubject();
            if (subject != null) metadata.put("subject", subject);
            String staffId = claims.get("staffId", String.class);
            if (staffId != null) metadata.put("staffId", staffId);

            TenantContext tenantContext = new DefaultTenantContext(tenantId, tenantName, metadata);

            return Optional.of(new ValidatedToken(tenantContext, subject, roles));

        } catch (Exception e) {
            log.debug("JWT validation failed: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Accepts only an uncompressed compact JWS: at most {@link #MAX_TOKEN_LENGTH} chars, exactly
     * three dot-separated parts (a JWE has five) and no {@code zip} header. JJWT through 0.13.0
     * inflates compressed payloads without a size limit (CVE-2026-142242), and JaiClaw never
     * issues compressed tokens, so they are refused before the parser sees them.
     */
    static boolean isPlainCompactJws(String token) {
        if (token == null || token.isEmpty() || token.length() > MAX_TOKEN_LENGTH) {
            return false;
        }
        int first = token.indexOf('.');
        int second = first < 0 ? -1 : token.indexOf('.', first + 1);
        if (first <= 0 || second < 0 || token.indexOf('.', second + 1) >= 0) {
            return false;
        }
        try {
            String header = new String(Base64.getUrlDecoder().decode(token.substring(0, first)),
                    StandardCharsets.UTF_8);
            return !header.contains("\"zip\"");
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private List<String> extractRoles(Claims claims) {
        Object rolesObj = claims.get(roleClaim);
        if (rolesObj instanceof List<?> list) {
            return list.stream().map(Object::toString).toList();
        }
        if (rolesObj instanceof String s) {
            return Arrays.asList(s.split(","));
        }
        return List.of();
    }

    /**
     * A validated JWT token with extracted tenant context, subject, and roles.
     */
    public record ValidatedToken(
            TenantContext tenantContext,
            String subject,
            List<String> roles
    ) {}
}
