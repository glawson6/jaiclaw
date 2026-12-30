package io.jaiclaw.security

import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.boot.test.context.runner.WebApplicationContextRunner
import org.springframework.security.web.SecurityFilterChain
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

/**
 * SEV-007 (2.0.0): out-of-the-box security posture of an app that has
 * jaiclaw-security on the classpath (every starter-based servlet app).
 */
class JaiClawSecurityDefaultsSpec extends Specification {

    @TempDir
    Path tempDir

    private WebApplicationContextRunner web() {
        return new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        SecurityAutoConfiguration,
                        JaiClawSecurityAutoConfiguration,
                        JaiClawSecurityPostureAutoConfiguration))
                .withPropertyValues("jaiclaw.security.api-key-file=${tempDir.resolve('api-key')}")
    }

    def "with nothing configured a servlet app runs in api-key mode with a generated, persisted key"() {
        expect:
        web().run { ctx ->
            assert ctx.startupFailure == null
            assert ctx.getBean(JaiClawSecurityProperties).mode() == "api-key"
            assert ctx.getBeansOfType(SecurityFilterChain).size() == 1
            ApiKeyProvider provider = ctx.getBean(ApiKeyProvider)
            assert provider.source == "generated"
            assert provider.resolvedKey.startsWith("jaiclaw_ak_")
            assert Files.readString(tempDir.resolve("api-key")).trim() == provider.resolvedKey
            assert provider.keyFilePath == tempDir.resolve("api-key").toString()
        }
    }

    def "an explicit key is used as-is and nothing is written"() {
        expect:
        web().withPropertyValues("jaiclaw.security.api-key=my-explicit-key").run { ctx ->
            assert ctx.getBean(ApiKeyProvider).resolvedKey == "my-explicit-key"
            assert !Files.exists(tempDir.resolve("api-key"))
        }
    }

    def "mode=none is refused when jaiclaw.security.production=true — even on loopback with the waiver"() {
        expect:
        web().withPropertyValues(
                "jaiclaw.security.mode=none",
                "server.address=127.0.0.1",
                "jaiclaw.security.allow-none-on-public-bind=true",
                "jaiclaw.security.production=true").run { ctx ->
            assert ctx.startupFailure != null
            assert rootCauseMessage(ctx.startupFailure).contains("jaiclaw.security.production=true")
        }
    }

    def "mode=none still works locally when production is not set"() {
        expect:
        web().withPropertyValues("jaiclaw.security.mode=none", "server.address=127.0.0.1").run { ctx ->
            assert ctx.startupFailure == null
        }
    }

    def "production=true does not affect api-key mode"() {
        expect:
        web().withPropertyValues("jaiclaw.security.production=true").run { ctx ->
            assert ctx.startupFailure == null
            assert ctx.getBeansOfType(SecurityFilterChain).size() == 1
        }
    }

    def "a non-web application gets no JaiClaw filter chain and no generated key, but keeps the posture check"() {
        expect:
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        JaiClawSecurityAutoConfiguration,
                        JaiClawSecurityPostureAutoConfiguration))
                .withPropertyValues("jaiclaw.security.api-key-file=${tempDir.resolve('api-key')}")
                .run { ctx ->
                    assert ctx.startupFailure == null
                    assert ctx.getBeansOfType(ApiKeyProvider).isEmpty()
                    assert ctx.getBeansOfType(SecurityFilterChain).isEmpty()
                    assert ctx.getBeansOfType(FipsPostureStartupCheck).size() == 1
                    assert !Files.exists(tempDir.resolve("api-key"))
                }
    }

    private static String rootCauseMessage(Throwable t) {
        Throwable cur = t
        while (cur.cause != null && cur.cause != cur) {
            cur = cur.cause
        }
        return cur.message ?: ""
    }
}
