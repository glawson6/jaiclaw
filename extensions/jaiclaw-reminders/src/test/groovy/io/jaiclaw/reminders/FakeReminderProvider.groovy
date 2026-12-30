package io.jaiclaw.reminders

import io.jaiclaw.calendar.model.Reminder
import io.jaiclaw.calendar.model.ReminderStatus
import io.jaiclaw.calendar.provider.CalendarNotFoundException
import io.jaiclaw.calendar.provider.ReminderProvider
import io.jaiclaw.calendar.provider.ReminderTransitions
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono

import java.time.Duration
import java.time.Instant

/** In-memory provider built on ReminderTransitions, with a call log and failure switches. */
class FakeReminderProvider implements ReminderProvider {

    final Map<String, Reminder> store = Collections.synchronizedMap(new LinkedHashMap<>())
    final List<String> log
    boolean failUpdates = false
    RuntimeException markSentError = null

    FakeReminderProvider(List<String> log = Collections.synchronizedList([])) {
        this.log = log
    }

    Reminder put(Reminder r) {
        store[r.id()] = r
        r
    }

    Reminder get(String id) { store[id] }

    @Override
    Mono<Reminder> createReminder(Reminder reminder) {
        Mono.just(put(ReminderTransitions.prepareNew(reminder, Instant.now())))
    }

    @Override
    Mono<Reminder> getReminder(String tenantId, String reminderId) {
        Mono.justOrEmpty(store[reminderId])
    }

    @Override
    Flux<Reminder> listReminders(String tenantId, String eventId, ReminderStatus status, Integer limit) {
        Flux.fromIterable(store.values().findAll {
            (eventId == null || it.eventId() == eventId) && (status == null || it.status() == status)
        }.sort { it.fireAt() })
    }

    @Override
    Flux<Reminder> listDueReminders(String tenantId, Instant asOf, Duration lookback, Integer limit) {
        log << "listDue"
        def due = store.values().findAll { ReminderTransitions.isDue(it, asOf.minus(lookback), asOf) }
                .sort { it.effectiveFireAt() }
        Flux.fromIterable(limit ? due.take(limit) : due)
    }

    @Override
    Mono<Reminder> updateReminder(String tenantId, String reminderId, Map<String, Object> updates) {
        log << "update:" + reminderId
        if (failUpdates) return Mono.error(new UnsupportedOperationException("no updates"))
        Mono.fromCallable { put(ReminderTransitions.applyUpdates(require(reminderId), updates, Instant.now())) }
    }

    @Override
    synchronized Mono<Reminder> markSent(String tenantId, String reminderId, Instant at, List<String> channels) {
        log << "markSent:" + reminderId
        if (markSentError) return Mono.error(markSentError)
        Mono.fromCallable { put(ReminderTransitions.markSent(require(reminderId), at, channels)) }
    }

    @Override
    Mono<Reminder> acknowledge(String tenantId, String reminderId, Instant at) {
        Mono.fromCallable { put(ReminderTransitions.acknowledge(require(reminderId), at)) }
    }

    @Override
    Mono<Reminder> snooze(String tenantId, String reminderId, Instant until) {
        log << "snooze:" + reminderId
        Mono.fromCallable { put(ReminderTransitions.snooze(require(reminderId), until, Instant.now())) }
    }

    @Override
    Mono<Void> deleteReminder(String tenantId, String reminderId) {
        store.remove(reminderId)
        Mono.empty()
    }

    @Override
    Flux<Reminder> rescheduleForEvent(String tenantId, String eventId, Instant newEventStart) { Flux.empty() }

    @Override
    Flux<Reminder> cancelForEvent(String tenantId, String eventId) { Flux.empty() }

    private Reminder require(String id) {
        def r = store[id]
        if (r == null) throw new CalendarNotFoundException("Reminder", id)
        r
    }
}
