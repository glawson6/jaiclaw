package io.jaiclaw.reminders.jobs;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Default prompts of the LLM follow-up jobs and the placeholder renderer.
 *
 * <p>Placeholders: {@code {tool:list_events}} becomes the tool name with
 * {@code jaiclaw.reminders.tool-prefix} in front (so prompts work whether the calendar tools are
 * local or remote MCP tools registered with a prefix), {@code {zone}} becomes the time zone.
 *
 * <p>Every prompt ends with the {@code NO_UPDATE} rule: a quiet run answers exactly
 * {@code NO_UPDATE}, which the cron delivery handler does not send.
 */
public final class ReminderPrompts {

    private ReminderPrompts() {}

    private static final String TOOL_NOTE = """

            Use the calendar and reminder tools available to you. If a tool named above is not \
            available under that exact name, use the one whose name ends with it (deployments may \
            add a prefix such as "calendar_"). Times are in time zone {zone}. Plain text, no tables.""";

    private static final String NO_UPDATE_RULE = """

            If there is nothing worth telling the user, answer exactly NO_UPDATE and nothing else.""";

    public static final String AGENDA = """
            Scheduled morning agenda. Gather today's schedule:
            1. Events today: {tool:list_events} from the start to the end of today.
            2. Open tasks due today or already overdue: {tool:list_open_tasks}.
            3. Reminders that fire today: {tool:list_reminders}.
            Write a short agenda: events in time order with start times, then tasks (overdue first), \
            then anything that needs a decision. At most 15 lines. Quote each task's id in short \
            form so the user can reply "done <id>".""" + TOOL_NOTE + NO_UPDATE_RULE;

    public static final String FOLLOW_UP = """
            Scheduled follow-up on overdue tasks. Call {tool:list_open_tasks} for open tasks due \
            before now. For each overdue task propose one concrete next step: complete it \
            ({tool:complete_task}), move it to a specific new time ({tool:update_event}), or snooze \
            its reminder ({tool:snooze_reminder}). Do NOT change anything yourself in this run: ask \
            the user, quoting each task's short id, so they can reply "done <id>", \
            "move <id> to Friday 10:00" or "snooze <id> 1h".""" + TOOL_NOTE + NO_UPDATE_RULE;

    public static final String WEEKLY_REVIEW = """
            Scheduled weekly review. Using {tool:list_events}, {tool:list_open_tasks} and \
            {tool:list_reminders}:
            - Looking back 7 days: tasks completed, tasks still open or overdue.
            - Looking ahead 7 days: events, tasks due and reminders, grouped by day.
            Flag conflicts, overdue items and overloaded days, and suggest at most three changes \
            (do not make them). At most 25 lines.""" + TOOL_NOTE + NO_UPDATE_RULE;

    private static final Pattern TOOL = Pattern.compile("\\{tool:([A-Za-z0-9_.-]+)}");

    /** Replaces {@code {tool:x}} with {@code prefix + x} and {@code {zone}} with {@code zone}. */
    public static String render(String template, String toolPrefix, String zone) {
        if (template == null) return null;
        String prefix = toolPrefix == null ? "" : toolPrefix;
        Matcher m = TOOL.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(prefix + m.group(1)));
        }
        m.appendTail(sb);
        return sb.toString().replace("{zone}", zone == null ? "UTC" : zone);
    }
}
