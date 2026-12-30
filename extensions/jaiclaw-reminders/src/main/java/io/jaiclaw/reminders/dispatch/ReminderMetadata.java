package io.jaiclaw.reminders.dispatch;

import java.time.Instant;
import java.util.Map;

/**
 * Metadata keys this module writes onto reminders through
 * {@code ReminderProvider.updateReminder(tenant, id, {"metadata": {...}})}. Providers merge the
 * metadata map, so these keys live next to the provider's own ({@code rrule.*}, {@code sentChannels}).
 */
public final class ReminderMetadata {

    private ReminderMetadata() {}

    /** Number of deliveries that failed on every channel. */
    public static final String DELIVERY_ATTEMPTS = "delivery.attempts";
    /** Failure summary of the last failed delivery. */
    public static final String DELIVERY_LAST_ERROR = "delivery.lastError";
    /** ISO instant of the last failed delivery. */
    public static final String DELIVERY_LAST_FAILED_AT = "delivery.lastFailedAt";
    /** {@code true} once the dispatcher gave up re-arming the reminder. */
    public static final String DELIVERY_FAILED = "delivery.failed";

    /** ISO instant when the escalation was sent. */
    public static final String ESCALATED_AT = "escalation.at";
    /** The {@code sentAt} (ISO) of the delivery that was escalated — one escalation per delivery. */
    public static final String ESCALATED_FOR_SENT_AT = "escalation.forSentAt";
    /** Channel the escalation went to (absent until it was sent). */
    public static final String ESCALATED_CHANNEL = "escalation.channel";

    static int intValue(Map<String, Object> metadata, String key) {
        Object v = metadata.get(key);
        if (v instanceof Number n) return n.intValue();
        if (v != null) {
            try {
                return Integer.parseInt(v.toString().trim());
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return 0;
    }

    static String iso(Instant at) {
        return at == null ? null : at.toString();
    }
}
