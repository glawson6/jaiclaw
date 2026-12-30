package io.jaiclaw.calendar.provider

import com.redis.testcontainers.RedisContainer
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
import org.springframework.data.redis.core.ReactiveStringRedisTemplate
import org.testcontainers.DockerClientFactory
import org.testcontainers.utility.DockerImageName

/**
 * One Redis container per JVM for the real-Redis specs (Testcontainers, redis:7-alpine).
 * Specs guard themselves with {@code @Requires({ RedisTestSupport.dockerAvailable() })}.
 */
class RedisTestSupport {

    private static RedisContainer container
    private static LettuceConnectionFactory factory
    private static ReactiveStringRedisTemplate template

    static boolean dockerAvailable() {
        try {
            return DockerClientFactory.instance().isDockerAvailable()
        } catch (Throwable ignored) {
            return false
        }
    }

    static synchronized ReactiveStringRedisTemplate template() {
        if (template == null) {
            container = new RedisContainer(DockerImageName.parse('redis:7-alpine'))
            container.start()
            factory = new LettuceConnectionFactory(container.host, container.firstMappedPort)
            factory.afterPropertiesSet()
            factory.start()
            template = new ReactiveStringRedisTemplate(factory)
            Runtime.runtime.addShutdownHook(new Thread({ factory.destroy(); container.stop() }))
        }
        return template
    }

    static void flush() {
        template().execute({ conn -> conn.serverCommands().flushDb() } as org.springframework.data.redis.core.ReactiveRedisCallback)
                .blockLast()
    }
}
