package io.jaiclaw.cronmanager.policy;

import io.jaiclaw.core.tool.ToolProfile;
import io.jaiclaw.core.tool.ToolProfileHolder;
import io.jaiclaw.cronmanager.CronManagerProperties;
import io.jaiclaw.cronmanager.model.CronJobDefinition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * The single rule deciding which {@link ToolProfile} a cron job may run with (SEV-067).
 *
 * <p>A scheduled job runs unattended, later, with whatever tools its profile grants. Letting
 * the caller name that profile freely turns scheduling into privilege escalation: a chat user
 * whose agent runs at MINIMAL could create a FULL job (shell, kubectl, file writes) through
 * {@code create_job}. So the effective profile is always the <em>least privileged</em> of:
 * <ol>
 *   <li>the profile the caller requested,</li>
 *   <li>the caller's own profile, when it is known — the authenticated request's profile, read
 *       from {@link ToolProfileHolder} (set by the API-key, JWT and OIDC filters), and</li>
 *   <li>the operator ceiling, {@code jaiclaw.cron.manager.max-tool-profile} (default
 *       {@link CronManagerProperties#DEFAULT_MAX_TOOL_PROFILE MESSAGING}).</li>
 * </ol>
 * A request above the cap is clamped, not rejected. An unknown caller (no profile on the
 * thread — local shell commands, security mode {@code none}, programmatic callers) gets the
 * ceiling only.
 *
 * <p>The ceiling is applied a second time when a job runs ({@link #enforceAtRunTime}), so job
 * definitions stored before this rule existed — or written straight to the H2 table — cannot
 * run above it either.
 */
public final class JobToolProfilePolicy {

    private static final Logger log = LoggerFactory.getLogger(JobToolProfilePolicy.class);

    /** Profile a job gets when the caller does not name one. */
    public static final ToolProfile DEFAULT_REQUESTED_PROFILE = ToolProfile.MINIMAL;

    /** Property that sets the operator ceiling — quoted in log lines and tool results. */
    public static final String CEILING_PROPERTY = "jaiclaw.cron.manager.max-tool-profile";

    private final ToolProfile ceiling;
    /** Job ids already warned about at run time — log de-duplication only, holds no job data. */
    private final Set<String> runTimeWarned = ConcurrentHashMap.newKeySet();

    /**
     * @param ceiling the most privileged profile any job may run with; null means
     *                {@link CronManagerProperties#DEFAULT_MAX_TOOL_PROFILE}
     */
    public JobToolProfilePolicy(ToolProfile ceiling) {
        this.ceiling = ceiling != null ? ceiling : CronManagerProperties.DEFAULT_MAX_TOOL_PROFILE;
    }

    /** Policy with the default ceiling (MESSAGING). */
    public static JobToolProfilePolicy defaults() {
        return new JobToolProfilePolicy(CronManagerProperties.DEFAULT_MAX_TOOL_PROFILE);
    }

    public ToolProfile ceiling() {
        return ceiling;
    }

    /** Why a requested profile was lowered. */
    public enum Reason {
        /** The request was within every cap. */
        NOT_CLAMPED,
        /** The caller's own profile was the narrowest cap. */
        CALLER_PROFILE,
        /** The operator ceiling was the narrowest cap. */
        OPERATOR_CEILING
    }

    /**
     * Outcome of applying the rule.
     *
     * @param requested     what the caller asked for (never null — defaulted to MINIMAL)
     * @param effective     what the job gets
     * @param callerProfile the caller's own profile, or null when unknown
     * @param ceiling       the operator ceiling in force
     * @param reason        which cap lowered the request, if any
     */
    public record Decision(ToolProfile requested, ToolProfile effective,
                           ToolProfile callerProfile, ToolProfile ceiling, Reason reason) {

        public boolean clamped() {
            return reason != Reason.NOT_CLAMPED;
        }

        /** Human-readable cause, e.g. {@code "your own tool profile MINIMAL"}. */
        public String capDescription() {
            return switch (reason) {
                case NOT_CLAMPED -> "not capped";
                case CALLER_PROFILE -> "your own tool profile " + callerProfile;
                case OPERATOR_CEILING -> "the operator ceiling " + CEILING_PROPERTY + "=" + ceiling;
            };
        }
    }

    /**
     * Apply the rule to an explicit caller profile.
     *
     * @param requested     requested profile; null means {@link #DEFAULT_REQUESTED_PROFILE}
     * @param callerProfile the caller's own profile, or null when unknown (ceiling only)
     */
    public Decision decide(ToolProfile requested, ToolProfile callerProfile) {
        ToolProfile asked = requested != null ? requested : DEFAULT_REQUESTED_PROFILE;
        ToolProfile effective = asked;
        Reason reason = Reason.NOT_CLAMPED;
        if (ceiling.privilege() < effective.privilege()) {
            effective = ceiling;
            reason = Reason.OPERATOR_CEILING;
        }
        // A caller profile at or below the ceiling is the more specific explanation, so it wins ties.
        if (callerProfile != null && callerProfile.privilege() < asked.privilege()
                && callerProfile.privilege() <= effective.privilege()) {
            effective = callerProfile;
            reason = Reason.CALLER_PROFILE;
        }
        return new Decision(asked, effective, callerProfile, ceiling, reason);
    }

    /** Apply the rule with the caller profile of the current request ({@link ToolProfileHolder}). */
    public Decision decideForCurrentCaller(ToolProfile requested) {
        return decide(requested, ToolProfileHolder.get());
    }

    /**
     * Clamp a definition that is about to be stored. Logs at INFO when the profile was lowered.
     *
     * @return the definition with the effective profile (the same instance when unchanged)
     */
    public CronJobDefinition enforceOnCreate(CronJobDefinition definition) {
        Objects.requireNonNull(definition, "definition");
        Decision decision = decideForCurrentCaller(definition.toolProfile());
        if (!decision.clamped()) {
            return definition;
        }
        logClamp(definition.id(), decision);
        return definition.withToolProfile(decision.effective());
    }

    /** INFO line for a create-time clamp — shared so every entry point logs the same shape. */
    public void logClamp(String jobId, Decision decision) {
        log.info("Cron job tool profile capped: jobId={} requested={} effective={} reason={} "
                        + "(callerProfile={}, ceiling={})",
                jobId, decision.requested(), decision.effective(), decision.reason(),
                decision.callerProfile(), decision.ceiling());
    }

    /**
     * Profile a stored job actually runs with: its stored profile capped at the ceiling. There is
     * no caller at run time, so only the ceiling applies. Logs a WARN the first time a given job
     * id is clamped, so a legacy FULL job shows up in the log without flooding it every run.
     */
    public ToolProfile enforceAtRunTime(CronJobDefinition definition) {
        Objects.requireNonNull(definition, "definition");
        Decision decision = decide(definition.toolProfile(), null);
        if (decision.clamped()) {
            String jobId = definition.id();
            if (runTimeWarned.add(jobId == null ? "<no-id>" : jobId)) {
                log.warn("Stored cron job {} has tool profile {} above the ceiling {}={}; it runs "
                                + "with {}. Re-create the job, or raise the ceiling explicitly if it "
                                + "really needs more.",
                        jobId, decision.requested(), CEILING_PROPERTY, ceiling, decision.effective());
            }
        }
        return decision.effective();
    }

    /**
     * Parse a caller-supplied profile name, case-insensitively. Blank or null yields
     * {@link #DEFAULT_REQUESTED_PROFILE}; anything else unrecognised yields empty.
     */
    public static Optional<ToolProfile> parse(String value) {
        if (value == null || value.isBlank()) {
            return Optional.of(DEFAULT_REQUESTED_PROFILE);
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        for (ToolProfile profile : ToolProfile.values()) {
            if (profile.name().equals(normalized)) {
                return Optional.of(profile);
            }
        }
        return Optional.empty();
    }

    /** Comma-separated list of valid profile names, for error messages. */
    public static String validProfileNames() {
        return Arrays.stream(ToolProfile.values()).map(Enum::name).collect(Collectors.joining(", "));
    }
}
