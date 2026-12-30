package io.jaiclaw.calendar.provider;

import io.jaiclaw.calendar.model.Reminder;
import io.jaiclaw.calendar.model.ReminderStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Redis-backed {@link ReminderProvider}, sharing the {@link ReactiveStringRedisTemplate} and
 * key namespace with {@link RedisCalendarProvider}.
 *
 * <p>Key layout:
 * <ul>
 *   <li>{@code tenant:{t}:reminder:{id}} → Reminder JSON</li>
 *   <li>{@code tenant:{t}:reminders:due} → ZSET of reminder ids, holding <em>only</em> PENDING or
 *       SNOOZED reminders, scored by the effective fire time ({@code snoozedUntil}, else
 *       {@code fireAt}) in epoch seconds. {@link #listDueReminders} is a {@code ZRANGEBYSCORE}.</li>
 *   <li>{@code tenant:{t}:reminders:all} → SET of every reminder id of the tenant (for unfiltered
 *       {@link #listReminders}).</li>
 *   <li>{@code tenant:{t}:event:{eventId}:reminders} → SET of the ids of an event's reminders.</li>
 * </ul>
 *
 * <p><b>markSent atomicity.</b> The claim is the {@code ZREM} of the reminder's member from the
 * due ZSET. Redis executes ZREM atomically and returns 1 to exactly one caller; a second
 * concurrent caller gets 0 and a {@link ReminderConflictException}. Only the winner writes the
 * SENT (or re-armed) state. A Lua script (check status + ZREM + SET in one step) would also close
 * the narrower window in which a concurrent {@code snooze}/{@code update} overlaps a claim, but
 * ZREM was chosen because it needs no script management, behaves the same on Redis Cluster
 * (single key) and keeps the provider testable with a mocked template. The overlap case is
 * self-healing: due reads re-check the stored status, and a member whose JSON is not armed is
 * never returned or claimable.
 */
public class RedisReminderProvider implements ReminderProvider {

    private static final Logger log = LoggerFactory.getLogger(RedisReminderProvider.class);

    static final String REMINDER_KEY_PATTERN = "tenant:%s:reminder:%s";
    static final String DUE_KEY_PATTERN = "tenant:%s:reminders:due";
    static final String ALL_KEY_PATTERN = "tenant:%s:reminders:all";
    static final String EVENT_REMINDERS_KEY_PATTERN = "tenant:%s:event:%s:reminders";

    private final ReactiveStringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public RedisReminderProvider(ReactiveStringRedisTemplate redis, ObjectMapper objectMapper) {
        this(redis, objectMapper, Clock.systemUTC());
    }

    public RedisReminderProvider(ReactiveStringRedisTemplate redis, ObjectMapper objectMapper, Clock clock) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public static String reminderKey(String tenantId, String id) { return String.format(REMINDER_KEY_PATTERN, tenantId, id); }
    public static String dueKey(String tenantId) { return String.format(DUE_KEY_PATTERN, tenantId); }
    public static String allKey(String tenantId) { return String.format(ALL_KEY_PATTERN, tenantId); }
    public static String eventRemindersKey(String tenantId, String eventId) {
        return String.format(EVENT_REMINDERS_KEY_PATTERN, tenantId, eventId);
    }

    @Override
    public Mono<Reminder> createReminder(Reminder reminder) {
        return Mono.fromCallable(() -> ReminderTransitions.prepareNew(reminder, clock.instant()))
                .flatMap(this::save)
                .doOnSuccess(r -> log.debug("Created reminder {} for tenant {} at {}", r.id(), r.tenantId(), r.fireAt()));
    }

    @Override
    public Mono<Reminder> getReminder(String tenantId, String reminderId) {
        return redis.opsForValue().get(reminderKey(tenantId, reminderId))
                .filter(json -> !json.isBlank())
                .flatMap(this::deserialize);
    }

    @Override
    public Flux<Reminder> listReminders(String tenantId, String eventId, ReminderStatus status, Integer limit) {
        String setKey = eventId != null ? eventRemindersKey(tenantId, eventId) : allKey(tenantId);
        Flux<Reminder> flux = redis.opsForSet().members(setKey)
                .flatMap(id -> getReminder(tenantId, id))
                .filter(r -> status == null || status == r.status())
                .sort(Comparator.comparing(Reminder::fireAt).thenComparing(Reminder::id));
        return limit != null && limit > 0 ? flux.take(limit) : flux;
    }

    @Override
    public Flux<Reminder> listDueReminders(String tenantId, Instant asOf, Duration lookback, Integer limit) {
        Instant to = asOf != null ? asOf : clock.instant();
        Instant from = to.minus(lookback != null ? lookback : Duration.ofHours(1));
        Range<Double> range = Range.closed((double) from.getEpochSecond(), (double) to.getEpochSecond());
        Flux<Reminder> flux = redis.opsForZSet().rangeByScore(dueKey(tenantId), range)
                .flatMapSequential(id -> getReminder(tenantId, id))
                .filter(r -> ReminderTransitions.isDue(r, from, to))
                .sort(Comparator.comparing(Reminder::effectiveFireAt).thenComparing(Reminder::id));
        return limit != null && limit > 0 ? flux.take(limit) : flux;
    }

    @Override
    public Mono<Reminder> updateReminder(String tenantId, String reminderId, Map<String, Object> updates) {
        return mutate(tenantId, reminderId, r -> ReminderTransitions.applyUpdates(r, updates, clock.instant()));
    }

    @Override
    public Mono<Reminder> markSent(String tenantId, String reminderId, Instant at, List<String> channels) {
        Instant when = at != null ? at : clock.instant();
        return require(tenantId, reminderId)
                .flatMap(current -> {
                    // Throws ReminderConflictException when not armed — before touching Redis.
                    Reminder next = ReminderTransitions.markSent(current, when, channels);
                    return redis.opsForZSet().remove(dueKey(tenantId), reminderId)
                            .flatMap(removed -> removed != null && removed > 0
                                    ? save(next)
                                    : Mono.error(ReminderConflictException.alreadyClaimed(reminderId, current.status())));
                });
    }

    @Override
    public Mono<Reminder> acknowledge(String tenantId, String reminderId, Instant at) {
        Instant when = at != null ? at : clock.instant();
        return mutate(tenantId, reminderId, r -> ReminderTransitions.acknowledge(r, when));
    }

    @Override
    public Mono<Reminder> snooze(String tenantId, String reminderId, Instant until) {
        return mutate(tenantId, reminderId, r -> ReminderTransitions.snooze(r, until, clock.instant()));
    }

    @Override
    public Mono<Void> deleteReminder(String tenantId, String reminderId) {
        return require(tenantId, reminderId)
                .flatMap(r -> Mono.when(
                        redis.opsForValue().delete(reminderKey(tenantId, reminderId)),
                        redis.opsForZSet().remove(dueKey(tenantId), reminderId),
                        redis.opsForSet().remove(allKey(tenantId), reminderId),
                        r.isEventLinked()
                                ? redis.opsForSet().remove(eventRemindersKey(tenantId, r.eventId()), reminderId)
                                : Mono.empty()))
                .then();
    }

    @Override
    public Flux<Reminder> rescheduleForEvent(String tenantId, String eventId, Instant newEventStart) {
        return forEvent(tenantId, eventId, r -> ReminderTransitions.rescheduleForEvent(r, newEventStart, clock.instant()));
    }

    @Override
    public Flux<Reminder> cancelForEvent(String tenantId, String eventId) {
        return forEvent(tenantId, eventId, r -> ReminderTransitions.cancelForEvent(r, clock.instant()));
    }

    @Override
    public String getProviderName() {
        return "redis";
    }

    // --- internals ---

    private Mono<Reminder> require(String tenantId, String reminderId) {
        return getReminder(tenantId, reminderId)
                .switchIfEmpty(Mono.error(() -> CalendarNotFoundException.reminder(reminderId)));
    }

    private Mono<Reminder> mutate(String tenantId, String reminderId, Function<Reminder, Reminder> change) {
        return require(tenantId, reminderId).map(change).flatMap(this::save);
    }

    private Flux<Reminder> forEvent(String tenantId, String eventId, Function<Reminder, Optional<Reminder>> change) {
        return redis.opsForSet().members(eventRemindersKey(tenantId, eventId))
                .flatMap(id -> getReminder(tenantId, id))
                .flatMap(r -> change.apply(r).map(this::save).orElse(Mono.empty()));
    }

    /** Writes the JSON and keeps the indexes consistent with the reminder's status. */
    private Mono<Reminder> save(Reminder r) {
        String tenantId = r.tenantId();
        String dueKey = dueKey(tenantId);
        return serialize(r).flatMap(json -> Mono.when(
                        redis.opsForValue().set(reminderKey(tenantId, r.id()), json),
                        redis.opsForSet().add(allKey(tenantId), r.id()),
                        r.isEventLinked()
                                ? redis.opsForSet().add(eventRemindersKey(tenantId, r.eventId()), r.id())
                                : Mono.empty(),
                        r.status().isArmed()
                                ? redis.opsForZSet().add(dueKey, r.id(), (double) r.effectiveFireAt().getEpochSecond())
                                : redis.opsForZSet().remove(dueKey, r.id()))
                .thenReturn(r));
    }

    private Mono<Reminder> deserialize(String json) {
        try {
            return Mono.just(objectMapper.readValue(json, Reminder.class));
        } catch (JacksonException e) {
            log.error("Failed to deserialize Reminder: {}", e.getMessage());
            return Mono.error(new RuntimeException("Failed to deserialize Reminder", e));
        }
    }

    private Mono<String> serialize(Reminder r) {
        try {
            return Mono.just(objectMapper.writeValueAsString(r));
        } catch (JacksonException e) {
            return Mono.error(new RuntimeException("Failed to serialize Reminder", e));
        }
    }
}
