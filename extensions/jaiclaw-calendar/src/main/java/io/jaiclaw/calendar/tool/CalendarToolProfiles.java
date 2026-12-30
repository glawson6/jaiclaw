package io.jaiclaw.calendar.tool;

import io.jaiclaw.core.tool.ToolDefinition;
import io.jaiclaw.core.tool.ToolProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import java.util.Set;

/**
 * The tool profiles each calendar / reminder tool is visible in (1.5.0).
 *
 * <p>Since 1.5.0 the caller's tool profile is enforced and the deployment default
 * is {@link ToolProfile#MINIMAL}. A {@link ToolDefinition} built with the
 * four-argument constructor is {@link ToolProfile#FULL}-only, so before this class
 * existed no calendar tool was visible at the default profile. The tagging is
 * decided by the tool's <em>base name</em> — its name with the {@code calendar_}
 * prefix (and an optional caller-supplied prefix, such as an MCP server's
 * registry prefix) removed:
 *
 * <ul>
 *   <li><b>Read</b> tools — {@link #READ_PROFILES}: {@code MINIMAL},
 *       {@code WEBHOOK_SAFE}, {@code MESSAGING}, {@code CODING}.</li>
 *   <li><b>Write</b> tools — {@link #WRITE_PROFILES}: {@code MESSAGING},
 *       {@code CODING}. They change state, so neither the default
 *       {@code MINIMAL} profile nor an unauthenticated webhook
 *       ({@code WEBHOOK_SAFE}) reaches them.</li>
 *   <li>Any other name stays {@code FULL}-only (fail closed) and is logged at
 *       DEBUG, so a tool added later is not silently exposed.</li>
 * </ul>
 *
 * {@code FULL} sees every tool regardless ({@link ToolDefinition#isAvailableIn}).
 *
 * <p>Usage from a tool that is not an {@link AbstractCalendarTool} (for example
 * one delegating to an MCP calendar server):
 * <pre>{@code
 * ToolDefinition def = CalendarToolProfiles.withProfiles(bridgedDefinition);
 * Set<ToolProfile> profiles = CalendarToolProfiles.forTool(mcpTool.name()); // "list_reminders"
 * }</pre>
 */
public final class CalendarToolProfiles {

    private static final Logger log = LoggerFactory.getLogger(CalendarToolProfiles.class);

    /** Prefix every built-in calendar tool carries ({@code calendar_list_events}). */
    public static final String CALENDAR_PREFIX = "calendar_";

    /** Profiles of a read-only calendar / reminder tool. */
    public static final Set<ToolProfile> READ_PROFILES = Set.of(
            ToolProfile.MINIMAL, ToolProfile.WEBHOOK_SAFE, ToolProfile.MESSAGING, ToolProfile.CODING);

    /** Profiles of a calendar / reminder tool that changes state. */
    public static final Set<ToolProfile> WRITE_PROFILES = Set.of(
            ToolProfile.MESSAGING, ToolProfile.CODING);

    /** Profiles of a tool this class does not know: FULL only. */
    public static final Set<ToolProfile> UNKNOWN_PROFILES = Set.of(ToolProfile.FULL);

    /** Base names of the read-only tools. */
    public static final Set<String> READ_TOOLS = Set.of(
            "list_events", "get_event", "get_available_slots", "list_calendars", "time_lookup",
            "list_reminders", "get_reminder", "list_due_reminders", "list_open_tasks");

    /** Base names of the tools that change state. */
    public static final Set<String> WRITE_TOOLS = Set.of(
            "create_event", "update_event", "delete_event", "create_calendar",
            "create_reminder", "update_reminder", "delete_reminder",
            "complete_task", "snooze_reminder", "ack_reminder");

    private CalendarToolProfiles() {
    }

    /**
     * Profiles for a tool name. Strips a leading {@code calendar_} before the lookup.
     *
     * @param name a tool name — base ({@code list_reminders}) or prefixed
     *             ({@code calendar_list_reminders}); null or blank is unknown
     * @return {@link #READ_PROFILES}, {@link #WRITE_PROFILES} or {@link #UNKNOWN_PROFILES}
     */
    public static Set<ToolProfile> forTool(String name) {
        return forTool(name, null);
    }

    /**
     * Profiles for a tool name that may carry an additional prefix.
     *
     * @param name        tool name
     * @param extraPrefix a further prefix to strip first, e.g. an MCP registry prefix
     *                    such as {@code "calendar-server__"}; null or blank means none.
     *                    Matched case-insensitively, like {@code calendar_}.
     */
    public static Set<ToolProfile> forTool(String name, String extraPrefix) {
        String base = baseName(name, extraPrefix);
        if (READ_TOOLS.contains(base)) {
            return READ_PROFILES;
        }
        if (WRITE_TOOLS.contains(base)) {
            return WRITE_PROFILES;
        }
        log.debug("Calendar tool '{}' (base name '{}') has no profile mapping; keeping it FULL-only",
                name, base);
        return UNKNOWN_PROFILES;
    }

    /**
     * {@code definition} re-tagged with {@link #forTool(String)}'s profiles for its name.
     *
     * <p>Only a definition still carrying the constructor default ({@code FULL} only)
     * is re-tagged; one whose author chose profiles explicitly is returned unchanged.
     */
    public static ToolDefinition withProfiles(ToolDefinition definition) {
        return withProfiles(definition, null);
    }

    /** As {@link #withProfiles(ToolDefinition)}, stripping {@code extraPrefix} as well. */
    public static ToolDefinition withProfiles(ToolDefinition definition, String extraPrefix) {
        if (definition == null || !UNKNOWN_PROFILES.equals(definition.profiles())) {
            return definition;
        }
        Set<ToolProfile> profiles = forTool(definition.name(), extraPrefix);
        if (profiles.equals(definition.profiles())) {
            return definition;
        }
        return new ToolDefinition(
                definition.name(),
                definition.description(),
                definition.section(),
                definition.inputSchema(),
                profiles,
                definition.deferred(),
                definition.keywords(),
                definition.source());
    }

    /** The name with {@code extraPrefix} and then {@code calendar_} removed, lower-cased. */
    static String baseName(String name, String extraPrefix) {
        if (name == null) {
            return "";
        }
        String base = name.strip().toLowerCase(Locale.ROOT);
        if (extraPrefix != null && !extraPrefix.isBlank()) {
            String prefix = extraPrefix.strip().toLowerCase(Locale.ROOT);
            if (base.startsWith(prefix)) {
                base = base.substring(prefix.length());
            }
        }
        if (base.startsWith(CALENDAR_PREFIX)) {
            base = base.substring(CALENDAR_PREFIX.length());
        }
        return base;
    }
}
