package io.jaiclaw.reminders.delivery;

import io.jaiclaw.calendar.model.CalendarEvent;
import io.jaiclaw.calendar.model.EventKind;
import io.jaiclaw.calendar.model.Reminder;
import io.jaiclaw.channel.ChannelAdapter;
import io.jaiclaw.channel.ChannelMessage;
import io.jaiclaw.channel.ChannelRegistry;
import io.jaiclaw.channel.DeliveryResult;
import io.jaiclaw.reminders.autoconfigure.ReminderProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Formats reminders and sends them through the {@link ChannelRegistry}. No LLM involved.
 *
 * <ul>
 *   <li><b>Channels:</b> the reminder's own {@code channels}, else
 *       {@code jaiclaw.reminders.default-channels}; the pseudo channel {@code notification}
 *       expands to the default channels.</li>
 *   <li><b>Targets:</b> {@code jaiclaw.reminders.targets.<channel>} is the peer id (chat id,
 *       e-mail address, ...). Channels in {@link #TARGETLESS_CHANNELS} (the local macOS
 *       notification) need none and get {@link #LOCAL_PEER}.</li>
 *   <li>An unregistered channel or a missing target is logged at WARN and reported as a failed
 *       {@link ChannelOutcome}; the other channels still get the message.</li>
 * </ul>
 */
public class ReminderDeliveryService {

    private static final Logger log = LoggerFactory.getLogger(ReminderDeliveryService.class);

    /** Channels that deliver locally and need no target peer id. */
    public static final Set<String> TARGETLESS_CHANNELS = Set.of("macos");
    /** Channel name meaning "the configured default channels" (the calendar's {@code ReminderOffset} default type). */
    public static final String DEFAULTS_ALIAS = "notification";
    /** Peer id used for targetless channels. */
    public static final String LOCAL_PEER = "local";
    /** Metadata key a reminder may carry to mark the linked item as a task without a calendar lookup. */
    public static final String META_EVENT_KIND = "eventKind";

    /** A task counts as overdue once its due time is more than this far in the past. */
    private static final Duration OVERDUE_GRACE = Duration.ofMinutes(1);

    private final ChannelRegistry channelRegistry;
    private final ReminderFormatter formatter;
    private final ReminderProperties properties;
    private final ReminderEventResolver eventResolver;
    private final ZoneId zone;

    public ReminderDeliveryService(ChannelRegistry channelRegistry, ReminderFormatter formatter,
                                   ReminderProperties properties, ReminderEventResolver eventResolver) {
        this.channelRegistry = channelRegistry;
        this.formatter = formatter != null ? formatter : new PlainTextReminderFormatter();
        this.properties = properties != null ? properties : ReminderProperties.defaults();
        this.eventResolver = eventResolver != null ? eventResolver : ReminderEventResolver.NONE;
        this.zone = this.properties.zoneId();
    }

    /** The reminder's channels, else the configured defaults; lower-cased, de-duplicated. */
    public List<String> resolveChannels(Reminder reminder) {
        List<String> own = reminder.channels().stream()
                .filter(c -> c != null && !c.isBlank())
                .map(c -> c.trim().toLowerCase(Locale.ROOT))
                .flatMap(c -> DEFAULTS_ALIAS.equals(c) ? properties.defaultChannels().stream() : Stream.of(c))
                .distinct()
                .toList();
        return own.isEmpty() ? properties.defaultChannels() : own;
    }

    /** Peer id for a channel: the configured target, {@link #LOCAL_PEER} for targetless channels, else empty. */
    public Optional<String> resolveTarget(String channelId) {
        String key = channelId.toLowerCase(Locale.ROOT);
        String target = properties.targets().get(key);
        if (target != null) return Optional.of(target);
        return TARGETLESS_CHANNELS.contains(key) ? Optional.of(LOCAL_PEER) : Optional.empty();
    }

    /** Builds the notice: resolves the linked event and picks the template. */
    public ReminderNotice prepare(Reminder reminder, Instant now) {
        Optional<CalendarEvent> event = reminder.isEventLinked() ? safeResolve(reminder) : Optional.empty();
        return prepare(reminder, event.orElse(null), now);
    }

    /** Builds the notice for an already resolved (nullable) event. */
    public ReminderNotice prepare(Reminder reminder, CalendarEvent event, Instant now) {
        Instant dueAt = dueAt(reminder, event);
        NoticeKind kind = classify(reminder, event, dueAt, now);
        return new ReminderNotice(reminder, kind, event, dueAt, zone, now, false);
    }

    /** Looks up the linked event (never throws). */
    public Optional<CalendarEvent> resolveEvent(Reminder reminder) {
        return reminder.isEventLinked() ? safeResolve(reminder) : Optional.empty();
    }

    /** Sends the notice to every channel; returns the per-channel outcomes. */
    public DeliveryReport deliver(ReminderNotice notice, List<String> channels) {
        List<ChannelOutcome> outcomes = new ArrayList<>();
        for (String channel : channels) {
            outcomes.add(sendTo(notice, channel));
        }
        return new DeliveryReport(notice.reminder().id(), outcomes);
    }

    /**
     * Tries the channels in order and stops at the first one that accepts the message
     * (used for escalation: "next channel" semantics).
     */
    public DeliveryReport deliverFirstSuccessful(ReminderNotice notice, List<String> channels) {
        List<ChannelOutcome> outcomes = new ArrayList<>();
        for (String channel : channels) {
            ChannelOutcome outcome = sendTo(notice, channel);
            outcomes.add(outcome);
            if (outcome.succeeded()) break;
        }
        return new DeliveryReport(notice.reminder().id(), outcomes);
    }

    public ZoneId zone() {
        return zone;
    }

    private ChannelOutcome sendTo(ReminderNotice notice, String rawChannel) {
        String channelId = rawChannel.trim().toLowerCase(Locale.ROOT);
        String reminderId = notice.reminder().id();
        Optional<ChannelAdapter> adapter = channelRegistry.get(channelId);
        if (adapter.isEmpty()) {
            log.warn("Reminder {}: channel '{}' is not registered (available: {}) — skipped",
                    reminderId, channelId, channelRegistry.channelIds());
            return new ChannelOutcome(channelId, ChannelOutcome.Status.UNKNOWN_CHANNEL, "not registered");
        }
        Optional<String> target = resolveTarget(channelId);
        if (target.isEmpty()) {
            log.warn("Reminder {}: no target for channel '{}' — set jaiclaw.reminders.targets.{}",
                    reminderId, channelId, channelId);
            return new ChannelOutcome(channelId, ChannelOutcome.Status.NO_TARGET, "no target configured");
        }
        String text = formatter.format(notice, channelId);
        ChannelMessage message = ChannelMessage.outbound(
                UUID.randomUUID().toString(), channelId, null, target.get(), text);
        try {
            DeliveryResult result = adapter.get().sendMessage(message);
            if (result instanceof DeliveryResult.Success success) {
                log.info("Reminder {} delivered to {}", reminderId, channelId);
                return new ChannelOutcome(channelId, ChannelOutcome.Status.SENT, success.platformMessageId());
            }
            DeliveryResult.Failure failure = (DeliveryResult.Failure) result;
            log.warn("Reminder {}: delivery to {} failed [{}] {}", reminderId, channelId,
                    failure.errorCode(), failure.message());
            return new ChannelOutcome(channelId, ChannelOutcome.Status.FAILED,
                    failure.errorCode() + ": " + failure.message());
        } catch (RuntimeException e) {
            log.warn("Reminder {}: channel {} threw while sending: {}", reminderId, channelId, e.toString(), e);
            return new ChannelOutcome(channelId, ChannelOutcome.Status.FAILED, e.toString());
        }
    }

    private Optional<CalendarEvent> safeResolve(Reminder reminder) {
        try {
            Optional<CalendarEvent> event = eventResolver.resolve(reminder);
            return event == null ? Optional.empty() : event;
        } catch (RuntimeException e) {
            log.debug("Could not resolve event {} for reminder {}: {}", reminder.eventId(), reminder.id(), e.toString());
            return Optional.empty();
        }
    }

    /** Event start / task due time: from the event, else fireAt + offset for offset reminders. */
    static Instant dueAt(Reminder reminder, CalendarEvent event) {
        if (event != null && event.startTime() != null) return event.startTime();
        if (reminder.isEventLinked() && reminder.fireAt() != null && reminder.offsetMinutes() != null) {
            return reminder.fireAt().plusSeconds(reminder.offsetMinutes() * 60L);
        }
        return null;
    }

    static NoticeKind classify(Reminder reminder, CalendarEvent event, Instant dueAt, Instant now) {
        boolean task = event != null ? event.isTask() : isTaskByMetadata(reminder.metadata());
        if (task) {
            Instant due = dueAt != null ? dueAt : reminder.fireAt();
            return due != null && due.isBefore(now.minus(OVERDUE_GRACE)) ? NoticeKind.TASK_OVERDUE : NoticeKind.TASK_DUE;
        }
        if (event != null || reminder.isEventLinked()) return NoticeKind.EVENT;
        return NoticeKind.REMINDER;
    }

    private static boolean isTaskByMetadata(Map<String, Object> metadata) {
        Object kind = metadata.get(META_EVENT_KIND);
        if (kind == null) kind = metadata.get("kind");
        return kind != null && EventKind.TASK.name().equalsIgnoreCase(kind.toString().trim());
    }
}
