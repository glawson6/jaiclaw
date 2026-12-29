package io.jaiclaw.security.actuator;

import io.jaiclaw.core.tool.ToolProfile;
import io.jaiclaw.security.ApiKeyEntry;
import io.jaiclaw.security.ApiKeyStore;
import io.jaiclaw.security.ApiKeyToolProfileResolver;
import io.jaiclaw.security.JaiClawSecurityProperties;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Read-only view of the configured API keys, for diagnosing 401s and 403s.
 *
 * <p>Reports each key's <em>name</em>, tenant, role and effective tool
 * profile (with where that profile came from) — <strong>never key
 * material, and never a masked form of it</strong>. Nothing here helps an
 * attacker authenticate; it answers "which keys does this deployment know
 * about, and what is each bound to", which is exactly the question an operator
 * staring at a 403 needs answered.
 *
 * <p>Like every other actuator endpoint in this codebase, it performs no
 * authorization of its own. Adopters must front {@code /actuator/**} with the
 * same authentication they use for the rest of their admin surface.
 *
 * <p>Exposure is opt-in as usual:
 * {@code management.endpoints.web.exposure.include: jaiclaw-api-keys,health}.
 *
 * <p>1.2.0.
 */
@Endpoint(id = "jaiclaw-api-keys")
public class ApiKeyActuatorEndpoint {

    private final JaiClawSecurityProperties properties;
    private final ApiKeyStore store;
    private final ApiKeyToolProfileResolver toolProfileResolver;

    public ApiKeyActuatorEndpoint(JaiClawSecurityProperties properties, ApiKeyStore store) {
        this(properties, store, null);
    }

    /**
     * @param toolProfileResolver per-key profile resolution; {@code null} reports
     *                            every key on the default profile
     */
    public ApiKeyActuatorEndpoint(JaiClawSecurityProperties properties, ApiKeyStore store,
                                  ApiKeyToolProfileResolver toolProfileResolver) {
        this.properties = properties;
        this.store = store;
        this.toolProfileResolver = toolProfileResolver;
    }

    @ReadOperation
    public Map<String, Object> keys() {
        List<ApiKeyEntry> entries = properties.apiKeys();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", properties.mode());
        out.put("count", store != null && store.size() >= 0 ? store.size() : entries.size());
        out.put("defaultToolProfile", properties.defaultToolProfile());
        out.put("keys", entries.stream().map(this::summarize).toList());
        return out;
    }

    private Map<String, Object> summarize(ApiKeyEntry entry) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", entry.name());
        m.put("tenantId", entry.tenantId() == null ? "(none)" : entry.tenantId());
        m.put("role", entry.role() == null ? "(none)" : entry.role());
        m.put("source", entry.secretRef() != null ? "secret-ref" : "config");
        putToolProfile(m, entry);
        return m;
    }

    /**
     * {@code toolProfile} is the profile the key is held to;
     * {@code toolProfileSource} says why: {@code key} (its own
     * {@code tool-profile}), {@code role-mapping}, or {@code default}.
     */
    private void putToolProfile(Map<String, Object> m, ApiKeyEntry entry) {
        ToolProfile configured;
        try {
            configured = entry.parsedToolProfile();
        } catch (IllegalArgumentException e) {
            // Unreachable when the auto-configured store validated the entry at
            // startup; reported rather than thrown so the endpoint never fails.
            m.put("toolProfile", "(invalid: " + entry.toolProfile() + ")");
            m.put("toolProfileSource", "key");
            return;
        }
        if (configured != null) {
            m.put("toolProfile", configured.name());
            m.put("toolProfileSource", "key");
            return;
        }
        if (toolProfileResolver == null) {
            m.put("toolProfile", properties.resolvedDefaultToolProfile().name());
            m.put("toolProfileSource", "default");
            return;
        }
        ApiKeyStore.ApiKeyIdentity identity = new ApiKeyStore.ApiKeyIdentity(
                entry.name(), entry.tenantId(), entry.role(), null);
        Optional<ToolProfile> mapped = toolProfileResolver.explicitProfile(identity);
        m.put("toolProfile", toolProfileResolver.effectiveProfile(identity).name());
        m.put("toolProfileSource", mapped.isPresent() ? "role-mapping" : "default");
    }
}
