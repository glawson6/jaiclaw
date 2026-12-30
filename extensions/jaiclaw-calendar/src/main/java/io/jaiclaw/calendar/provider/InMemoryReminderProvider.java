package io.jaiclaw.calendar.provider;

import io.jaiclaw.calendar.model.Reminder;
import io.jaiclaw.calendar.model.ReminderStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * {@link ReminderProvider} backed by a {@link ConcurrentHashMap}. The default provider and
 * the reference used by tests. Every mutation runs inside {@link ConcurrentHashMap#compute},
 * so {@link #markSent} is an atomic claim: of two concurrent callers exactly one sees an
 * armed reminder; the other gets {@link ReminderConflictException}.
 */
public class InMemoryReminderProvider implements ReminderProvider {

    private static final Logger log = LoggerFactory.getLogger(InMemoryReminderProvider.class);

    private final ConcurrentHashMap<String, Reminder> reminders = new ConcurrentHashMap<>();
    private final Clock clock;

    public InMemoryReminderProvider() {
        this(Clock.systemUTC());
    }

    public InMemoryReminderProvider(Clock clock) {
        this.clock = clock;
    }

    private static String key(String tenantId, String reminderId) {
        return (tenantId == null ? "default" : tenantId) + ":" + reminderId;
    }

    private static boolean sameTenant(String tenantId, Reminder r) {
        String t = tenantId == null ? "default" : tenantId;
        String rt = r.tenantId() == null ? "default" : r.tenantId();
        return t.equals(rt);
    }

    @Override
    public Mono<Reminder> createReminder(Reminder reminder) {
        return Mono.fromCallable(() -> {
            Reminder stored = ReminderTransitions.prepareNew(reminder, clock.instant());
            Reminder previous = reminders.putIfAbsent(key(stored.tenantId(), stored.id()), stored);
            if (previous != null) {
                throw new IllegalArgumentException("Reminder already exists: " + stored.id());
            }
            log.debug("Created reminder {} for tenant {} at {}", stored.id(), stored.tenantId(), stored.fireAt());
            return stored;
        });
    }

    @Override
    public Mono<Reminder> getReminder(String tenantId, String reminderId) {
        return Mono.justOrEmpty(reminders.get(key(tenantId, reminderId)));
    }

    @Override
    public Flux<Reminder> listReminders(String tenantId, String eventId, ReminderStatus status, Integer limit) {
        Flux<Reminder> flux = Flux.defer(() -> Flux.fromIterable(new ArrayList<>(reminders.values())))
                .filter(r -> sameTenant(tenantId, r))
                .filter(r -> eventId == null || eventId.equals(r.eventId()))
                .filter(r -> status == null || status == r.status())
                .sort(Comparator.comparing(Reminder::fireAt).thenComparing(Reminder::id));
        return limit != null && limit > 0 ? flux.take(limit) : flux;
    }

    @Override
    public Flux<Reminder> listDueReminders(String tenantId, Instant asOf, Duration lookback, Integer limit) {
        Instant to = asOf != null ? asOf : clock.instant();
        Instant from = to.minus(lookback != null ? lookback : Duration.ofHours(1));
        Flux<Reminder> flux = Flux.defer(() -> Flux.fromIterable(new ArrayList<>(reminders.values())))
                .filter(r -> sameTenant(tenantId, r))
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
        return mutate(tenantId, reminderId, r -> ReminderTransitions.markSent(r, when, channels));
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
        return Mono.fromRunnable(() -> {
            if (reminders.remove(key(tenantId, reminderId)) == null) {
                throw CalendarNotFoundException.reminder(reminderId);
            }
        });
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
        return "in-memory";
    }

    public void clear() {
        reminders.clear();
    }

    public int size() {
        return reminders.size();
    }

    // --- internals ---

    private Mono<Reminder> mutate(String tenantId, String reminderId, Function<Reminder, Reminder> change) {
        return Mono.fromCallable(() -> {
            Reminder updated = reminders.computeIfPresent(key(tenantId, reminderId), (k, r) -> change.apply(r));
            if (updated == null) {
                throw CalendarNotFoundException.reminder(reminderId);
            }
            return updated;
        });
    }

    private Flux<Reminder> forEvent(String tenantId, String eventId, Function<Reminder, Optional<Reminder>> change) {
        return Flux.defer(() -> {
            List<Reminder> changed = new ArrayList<>();
            for (Reminder candidate : new ArrayList<>(reminders.values())) {
                if (!sameTenant(tenantId, candidate) || !eventId.equals(candidate.eventId())) continue;
                reminders.computeIfPresent(key(candidate.tenantId(), candidate.id()), (k, r) -> {
                    Optional<Reminder> next = change.apply(r);
                    next.ifPresent(changed::add);
                    return next.orElse(r);
                });
            }
            return Flux.fromIterable(changed);
        });
    }
}
