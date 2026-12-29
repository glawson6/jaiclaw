package io.jaiclaw.security;

import io.jaiclaw.core.tool.ToolProfile;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Resolves the {@link ToolProfile} an authenticated API key grants.
 *
 * <p>Resolution order, first match wins:
 * <ol>
 *   <li>the key's own {@code tool-profile}
 *       ({@link ApiKeyStore.ApiKeyIdentity#toolProfile()});</li>
 *   <li>the key's {@code role}, mapped through
 *       {@code jaiclaw.security.role-mapping.role-to-profile} by the same
 *       {@link RoleToolProfileResolver} JWT mode uses — so one mapping serves
 *       both credential types;</li>
 *   <li>{@code jaiclaw.security.default-tool-profile}.</li>
 * </ol>
 *
 * <p>{@link #explicitProfile} answers steps 1–2 only and returns empty for
 * step 3. The filter uses that to leave a defaulted key's principal without a
 * profile — "use the deployment default" — exactly as every key behaved before
 * per-key profiles existed, so a key that configures nothing changes nothing.
 *
 * <p>The legacy single key ({@code jaiclaw.security.api-key} or the generated
 * key) has no role and no profile, so it always lands on step 3.
 *
 * <p>1.5.0 (SEV-065).
 */
public class ApiKeyToolProfileResolver {

    private final RoleToolProfileResolver roleResolver;
    private final ToolProfile defaultProfile;

    /**
     * @param roleResolver   role mapping shared with JWT mode; {@code null} when
     *                       no mapping is available, which skips step 2
     * @param defaultProfile {@code jaiclaw.security.default-tool-profile}, parsed
     */
    public ApiKeyToolProfileResolver(RoleToolProfileResolver roleResolver, ToolProfile defaultProfile) {
        this.roleResolver = roleResolver;
        this.defaultProfile = Objects.requireNonNull(defaultProfile, "defaultProfile");
    }

    /**
     * The profile the key grants on its own account — its {@code tool-profile},
     * else its role's mapped profile — or empty when it should get the
     * deployment default.
     */
    public Optional<ToolProfile> explicitProfile(ApiKeyStore.ApiKeyIdentity identity) {
        if (identity == null) {
            return Optional.empty();
        }
        if (identity.toolProfile() != null) {
            return Optional.of(identity.toolProfile());
        }
        if (roleResolver != null && identity.role() != null) {
            return roleResolver.mapped(List.of(identity.role()));
        }
        return Optional.empty();
    }

    /** The profile the key is actually held to, after the default is applied. */
    public ToolProfile effectiveProfile(ApiKeyStore.ApiKeyIdentity identity) {
        return explicitProfile(identity).orElse(defaultProfile);
    }

    /** {@code jaiclaw.security.default-tool-profile}, parsed. */
    public ToolProfile defaultProfile() {
        return defaultProfile;
    }
}
