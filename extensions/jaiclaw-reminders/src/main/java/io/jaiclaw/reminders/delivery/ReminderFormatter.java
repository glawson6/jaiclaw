package io.jaiclaw.reminders.delivery;

/**
 * Renders a reminder message. Replace the default {@link PlainTextReminderFormatter} by
 * declaring a {@code ReminderFormatter} bean.
 *
 * <p>Convention: the first line is a short headline (the macOS channel shows it as the
 * notification title), and the message carries {@link ReminderIds#tag(String)} so a reply
 * can be matched back to the reminder.
 */
@FunctionalInterface
public interface ReminderFormatter {

    /**
     * @param notice    what to render
     * @param channelId the channel the text is for (lets a formatter adapt to Markdown/plain channels)
     */
    String format(ReminderNotice notice, String channelId);
}
