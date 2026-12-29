package io.jaiclaw.security;

import io.jaiclaw.core.tool.ToolProfile;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Maps JWT roles to {@link ToolProfile} values.
 * When a user has multiple roles, the highest-privilege profile wins.
 *
 * <p>Ranking uses {@link ToolProfile#privilege()}, not {@code ordinal()}. The
 * two disagree: declaration order puts {@code CODING} before {@code MESSAGING},
 * while the privilege lattice ranks {@code MESSAGING} below {@code CODING}
 * (sending a message is narrower than shell and filesystem access). Ranking by
 * ordinal therefore handed a user holding both roles the weaker profile.
 *
 * <p>Hierarchy: NONE &lt; MINIMAL &lt; WEBHOOK_SAFE &lt; MESSAGING &lt; CODING &lt; FULL.
 */
public class RoleToolProfileResolver {

    private final Map<String, ToolProfile> roleToProfile;
    private final ToolProfile defaultProfile;

    public RoleToolProfileResolver(Map<String, String> roleToProfileStrings, String defaultProfileString) {
        this.roleToProfile = roleToProfileStrings.entrySet().stream()
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        e -> ToolProfile.valueOf(e.getValue().toUpperCase())));
        this.defaultProfile = ToolProfile.valueOf(defaultProfileString.toUpperCase());
    }

    /**
     * Resolve the highest-privilege {@link ToolProfile} for the given roles.
     * Falls back to {@code defaultProfile} if no role matches.
     */
    public ToolProfile resolve(List<String> roles) {
        return mapped(roles).orElse(defaultProfile);
    }

    /**
     * The highest-privilege profile the mapping assigns to any of {@code roles},
     * or empty when none of them is mapped. Unlike {@link #resolve(List)} this
     * never substitutes the mapping's own default, so a caller with a different
     * fallback (an API key falls back to
     * {@code jaiclaw.security.default-tool-profile}) can apply its own.
     *
     * @since 1.5.0
     */
    public Optional<ToolProfile> mapped(List<String> roles) {
        if (roles == null || roles.isEmpty()) {
            return Optional.empty();
        }

        ToolProfile best = null;
        for (String role : roles) {
            if (role == null) {
                continue;
            }
            ToolProfile mappedProfile = roleToProfile.get(role);
            if (mappedProfile != null && (best == null || mappedProfile.privilege() > best.privilege())) {
                best = mappedProfile;
            }
        }
        return Optional.ofNullable(best);
    }

    /** Whether any role is mapped at all. */
    public boolean hasMappings() {
        return !roleToProfile.isEmpty();
    }
}
