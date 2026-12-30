package io.jaiclaw.cron.autoconfigure

import io.jaiclaw.agent.AgentRuntime
import io.jaiclaw.agent.session.SessionManager
import io.jaiclaw.channel.ChannelRegistry
import io.jaiclaw.core.model.CronJob
import io.jaiclaw.core.model.CronJobResult
import io.jaiclaw.core.tool.ToolProfile
import io.jaiclaw.cron.CronAgentRunner
import io.jaiclaw.cron.CronJobExecutor
import io.jaiclaw.cron.CronJobStore
import io.jaiclaw.cron.CronService
import io.jaiclaw.cron.JsonFileCronJobStore
import io.jaiclaw.cron.agent.AgentCronRunner
import io.jaiclaw.cron.delivery.ChannelCronDeliveryHandler
import io.jaiclaw.cron.delivery.CronDeliveryHandler
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path
import java.time.Duration

class CronAutoConfigurationSpec extends Specification {

    @TempDir
    Path tempDir

    ApplicationContextRunner runner() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(CronAutoConfiguration))
                .withPropertyValues("jaiclaw.cron.store-path=" + tempDir.resolve("jobs.json"))
    }

    def "provides a CronService with a JSON store and lifecycle by default"() {
        expect:
        runner().run { ctx ->
            assert ctx.getStartupFailure() == null
            assert ctx.getBeansOfType(CronService).size() == 1
            assert ctx.getBean(CronJobStore) instanceof JsonFileCronJobStore
            assert ctx.getBeansOfType(CronJobExecutor).size() == 1
            assert ctx.getBeansOfType(CronServiceLifecycle).size() == 1
            assert ctx.getBean(CronServiceLifecycle).isRunning()
            // no AgentRuntime / ChannelRegistry in this context
            assert ctx.getBeansOfType(CronAgentRunner).isEmpty()
            assert ctx.getBeansOfType(ChannelCronDeliveryHandler).isEmpty()
        }
    }

    def "binds properties with defaults"() {
        expect:
        runner().withPropertyValues("jaiclaw.cron.missed-run-grace=15m", "jaiclaw.cron.max-concurrent=2",
                "jaiclaw.cron.tool-profile=full").run { ctx ->
            def props = ctx.getBean(CronProperties)
            assert props.missedRunGrace() == Duration.ofMinutes(15)
            assert props.maxConcurrent() == 2
            assert props.timeout() == Duration.ofSeconds(600)
            assert props.toolProfile() == ToolProfile.FULL
            assert ctx.getBean(CronService).getMissedRunGrace() == Duration.ofMinutes(15)
        }
    }

    def "default store path is under the user's home"() {
        expect:
        CronProperties.defaults().storePath().endsWith(Path.of(".jaiclaw", "cron", "jobs.json").toString())
        CronProperties.defaults().enabled()
    }

    def "jaiclaw.cron.enabled=false turns it off"() {
        expect:
        runner().withPropertyValues("jaiclaw.cron.enabled=false").run { ctx ->
            assert ctx.getBeansOfType(CronService).isEmpty()
        }
    }

    def "wires the agent runner when AgentRuntime and SessionManager exist"() {
        expect:
        runner().withBean(AgentRuntime, { Mock(AgentRuntime) })
                .withBean(SessionManager, { Mock(SessionManager) })
                .run { ctx ->
                    assert ctx.getBean(CronAgentRunner) instanceof AgentCronRunner
                }
    }

    def "adds the channel delivery handler when a ChannelRegistry exists, plus any custom handlers"() {
        given:
        CronDeliveryHandler custom = { CronJob j, CronJobResult r -> } as CronDeliveryHandler

        expect:
        runner().withBean(ChannelRegistry, { new ChannelRegistry() })
                .withBean("customHandler", CronDeliveryHandler, { custom })
                .run { ctx ->
                    assert ctx.getBeansOfType(ChannelCronDeliveryHandler).size() == 1
                    def handlers = ctx.getBean(CronService).getDeliveryHandlers()
                    assert handlers.size() == 2
                    assert handlers.any { it instanceof ChannelCronDeliveryHandler }
                    assert handlers.contains(custom)
                }
    }

    def "user-defined beans win"() {
        given:
        def store = new JsonFileCronJobStore(tempDir.resolve("mine.json"))

        expect:
        runner().withBean(CronJobStore, { store }).run { ctx ->
            assert ctx.getBean(CronJobStore).is(store)
        }
    }

    def "without an agent runtime, prompt jobs fail with a clear error but the service works"() {
        expect:
        runner().run { ctx ->
            def service = ctx.getBean(CronService)
            service.addJob(CronJob.builder().id("p").name("Prompt").schedule("0 9 * * *").prompt("hi").enabled(true).build())
            def result = service.runNow("p")
            assert result instanceof CronJobResult.Failure
            assert (result as CronJobResult.Failure).error().contains("No agent runtime")
        }
    }
}
