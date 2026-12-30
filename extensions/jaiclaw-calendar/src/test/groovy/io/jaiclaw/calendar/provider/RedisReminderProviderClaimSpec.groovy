package io.jaiclaw.calendar.provider

import io.jaiclaw.calendar.model.Reminder
import io.jaiclaw.calendar.model.ReminderStatus
import io.jaiclaw.calendar.tool.CalendarTools
import org.springframework.data.redis.core.ReactiveSetOperations
import org.springframework.data.redis.core.ReactiveStringRedisTemplate
import org.springframework.data.redis.core.ReactiveValueOperations
import org.springframework.data.redis.core.ReactiveZSetOperations
import reactor.core.publisher.Mono
import spock.lang.Specification

import java.time.Instant

/**
 * Unit-level check of the markSent claim protocol (ZREM on the due ZSET) with a mocked
 * template, independent of Docker.
 */
class RedisReminderProviderClaimSpec extends Specification {

    ReactiveStringRedisTemplate redis = Mock()
    ReactiveValueOperations<String, String> valueOps = Mock()
    ReactiveSetOperations<String, String> setOps = Mock()
    ReactiveZSetOperations<String, String> zSetOps = Mock()
    def mapper = CalendarTools.createObjectMapper()
    RedisReminderProvider provider

    static final Instant AT = Instant.parse('2030-01-01T09:00:00Z')

    def setup() {
        redis.opsForValue() >> valueOps
        redis.opsForSet() >> setOps
        redis.opsForZSet() >> zSetOps
        provider = new RedisReminderProvider(redis, mapper)
    }

    String stored(ReminderStatus status) {
        mapper.writeValueAsString(Reminder.builder().id('r1').tenantId('t').title('x').fireAt(AT).status(status)
                .createdAt(AT).updatedAt(AT).build())
    }

    def "the caller whose ZREM removes the member wins and writes SENT"() {
        given:
        valueOps.get('tenant:t:reminder:r1') >> Mono.just(stored(ReminderStatus.PENDING))

        when:
        def sent = provider.markSent('t', 'r1', AT, []).block()

        then:
        1 * zSetOps.remove('tenant:t:reminders:due', 'r1') >> Mono.just(1L)
        1 * valueOps.set('tenant:t:reminder:r1', { it.contains('"status":"SENT"') }) >> Mono.just(true)
        _ * setOps.add(*_) >> Mono.just(1L)
        // SENT is not armed, so save() also ZREMs (no-op) instead of ZADD
        1 * zSetOps.remove('tenant:t:reminders:due', 'r1') >> Mono.just(0L)
        0 * zSetOps.add(*_)
        sent.status() == ReminderStatus.SENT
    }

    def "a caller whose ZREM returns 0 lost the race: conflict and nothing written"() {
        given:
        valueOps.get('tenant:t:reminder:r1') >> Mono.just(stored(ReminderStatus.PENDING))

        when:
        provider.markSent('t', 'r1', AT, []).block()

        then:
        1 * zSetOps.remove('tenant:t:reminders:due', 'r1') >> Mono.just(0L)
        0 * valueOps.set(*_)
        thrown(ReminderConflictException)
    }

    def "a reminder that is not armed is rejected before any ZREM"() {
        given:
        valueOps.get('tenant:t:reminder:r1') >> Mono.just(stored(ReminderStatus.SENT))

        when:
        provider.markSent('t', 'r1', AT, []).block()

        then:
        0 * zSetOps.remove(*_)
        thrown(ReminderConflictException)
    }

    def "an unknown reminder is not found"() {
        given:
        valueOps.get(_) >> Mono.empty()

        when:
        provider.markSent('t', 'nope', AT, []).block()

        then:
        thrown(CalendarNotFoundException)
    }
}
