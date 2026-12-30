package io.jaiclaw.calendar.provider

import io.jaiclaw.calendar.tool.CalendarTools
import spock.lang.Requires

import java.time.Duration

/**
 * The shared reminder contract against a real Redis (Testcontainers), plus the key layout.
 */
@Requires({ RedisTestSupport.dockerAvailable() })
class RedisReminderProviderIntegrationSpec extends ReminderProviderContractSpec {

    @Override
    ReminderProvider createProvider() {
        RedisTestSupport.flush()
        new RedisReminderProvider(RedisTestSupport.template(), CalendarTools.createObjectMapper())
    }

    def "key layout: JSON key, due ZSET scored by effective epoch seconds, all SET, event SET"() {
        given:
        def redis = RedisTestSupport.template()
        def r = create(eventId: 'e1', offsetMinutes: 10, fireAt: AS_OF)
        def dueKey = "tenant:${T}:reminders:due".toString()

        expect:
        redis.hasKey("tenant:${T}:reminder:${r.id()}".toString()).block()
        redis.opsForZSet().score(dueKey, r.id()).block() == (double) AS_OF.epochSecond
        redis.opsForSet().isMember("tenant:${T}:reminders:all".toString(), r.id()).block()
        redis.opsForSet().isMember("tenant:${T}:event:e1:reminders".toString(), r.id()).block()

        when: 'snoozed → rescored to snoozedUntil'
        def until = AS_OF.plus(Duration.ofMinutes(20))
        provider.snooze(T, r.id(), until).block()

        then:
        redis.opsForZSet().score(dueKey, r.id()).block() == (double) until.epochSecond

        when: 'claimed → removed from the due ZSET (only armed reminders live there)'
        provider.markSent(T, r.id(), AS_OF, []).block()

        then:
        redis.opsForZSet().score(dueKey, r.id()).block() == null
    }
}
