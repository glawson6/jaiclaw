package io.jaiclaw.reminders

import io.jaiclaw.calendar.provider.ReminderProvider
import io.jaiclaw.channel.ChannelRegistry
import io.jaiclaw.cron.CronService
import io.jaiclaw.cron.autoconfigure.CronAutoConfiguration
import io.jaiclaw.reminders.autoconfigure.ReminderAutoConfiguration
import io.jaiclaw.reminders.autoconfigure.ReminderProperties
import io.jaiclaw.reminders.autoconfigure.ReminderSchedulingLifecycle
import io.jaiclaw.reminders.delivery.PlainTextReminderFormatter
import io.jaiclaw.reminders.delivery.ReminderDeliveryService
import io.jaiclaw.reminders.delivery.ReminderFormatter
import io.jaiclaw.reminders.dispatch.ReminderDispatcher
import io.jaiclaw.reminders.dispatch.ReminderEscalator
import io.jaiclaw.reminders.jobs.ReminderJobRegistrar
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path
import java.time.Duration

class ReminderAutoConfigurationSpec extends Specification {

    @TempDir
    Path tempDir

    ApplicationContextRunner runner() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(CronAutoConfiguration, ReminderAutoConfiguration))
                .withPropertyValues("jaiclaw.cron.store-path=" + tempDir.resolve("jobs.json"))
    }

    ApplicationContextRunner withProviderAndChannels() {
        runner().withBean(ReminderProvider, { new FakeReminderProvider() })
                .withBean(ChannelRegistry, {
                    def r = new ChannelRegistry()
                    r.register(new RecordingChannel("telegram"))
                    r
                })
    }

    def "without a ReminderProvider the dispatcher is not created, the rest still is"() {
        expect:
        runner().withBean(ChannelRegistry, { new ChannelRegistry() }).run { ctx ->
            assert ctx.startupFailure == null
            assert ctx.getBeansOfType(ReminderDispatcher).isEmpty()
            assert ctx.getBeansOfType(ReminderDeliveryService).size() == 1
            assert ctx.getBeansOfType(ReminderJobRegistrar).size() == 1
            assert ctx.getBean(ReminderSchedulingLifecycle).isRunning()
            assert !ctx.getBean(CronService).isTask(ReminderDispatcher.JOB_ID)
        }
    }

    def "with a provider and channels the dispatcher is registered as a cron task on startup"() {
        expect:
        withProviderAndChannels().run { ctx ->
            assert ctx.startupFailure == null
            assert ctx.getBeansOfType(ReminderDispatcher).size() == 1
            assert ctx.getBeansOfType(ReminderEscalator).isEmpty()
            assert ctx.getBean(ReminderFormatter) instanceof PlainTextReminderFormatter
            CronService cron = ctx.getBean(CronService)
            assert cron.isTask(ReminderDispatcher.JOB_ID)
            assert cron.getJob(ReminderDispatcher.JOB_ID).get().schedule() == "* * * * *"
            assert cron.listJobs().size() == 1 // LLM jobs are off by default
        }
    }

    def "no ChannelRegistry means no delivery service and no dispatcher"() {
        expect:
        runner().withBean(ReminderProvider, { new FakeReminderProvider() }).run { ctx ->
            assert ctx.startupFailure == null
            assert ctx.getBeansOfType(ReminderDeliveryService).isEmpty()
            assert ctx.getBeansOfType(ReminderDispatcher).isEmpty()
        }
    }

    def "escalation and LLM jobs are opt-in"() {
        expect:
        withProviderAndChannels().withPropertyValues(
                "jaiclaw.reminders.escalation.enabled=true",
                "jaiclaw.reminders.escalation.channels=email,telegram",
                "jaiclaw.reminders.jobs.agenda.enabled=true",
                "jaiclaw.reminders.jobs.follow-up.enabled=true",
                "jaiclaw.reminders.jobs.follow-up.delivery-channel=telegram",
                "jaiclaw.reminders.jobs.follow-up.delivery-target=99",
                "jaiclaw.reminders.default-channels=telegram",
                "jaiclaw.reminders.targets.telegram=42").run { ctx ->
            assert ctx.startupFailure == null
            CronService cron = ctx.getBean(CronService)
            assert cron.isTask(ReminderEscalator.JOB_ID)
            assert cron.getJob(ReminderJobRegistrar.AGENDA_ID).get().deliveryTarget() == "42"
            assert cron.getJob(ReminderJobRegistrar.FOLLOW_UP_ID).get().deliveryTarget() == "99"
            assert cron.getJob(ReminderJobRegistrar.WEEKLY_REVIEW_ID).isEmpty()
        }
    }

    def "binds properties with defaults"() {
        expect:
        withProviderAndChannels().withPropertyValues(
                "jaiclaw.reminders.tenant-id=taptech-holdings",
                "jaiclaw.reminders.lookback=30m",
                "jaiclaw.reminders.default-channels=Telegram,macos",
                "jaiclaw.reminders.targets.telegram=12345",
                "jaiclaw.reminders.targets.email=me@x.io",
                "jaiclaw.reminders.zone=America/New_York",
                "jaiclaw.reminders.tool-prefix=calendar_",
                "jaiclaw.reminders.jobs.weekly-review.schedule=0 9 * * SAT").run { ctx ->
            ReminderProperties p = ctx.getBean(ReminderProperties)
            assert p.enabled()
            assert p.tenantId() == "taptech-holdings"
            assert p.dispatchSchedule() == "* * * * *"
            assert p.lookback() == Duration.ofMinutes(30)
            assert p.batchLimit() == 50
            assert p.defaultChannels() == ["telegram", "macos"]
            assert p.targets() == [telegram: "12345", email: "me@x.io"]
            assert p.zone() == "America/New_York"
            assert p.maxDeliveryAttempts() == 3
            assert p.providerTimeout() == Duration.ofSeconds(30)
            assert p.toolPrefix() == "calendar_"
            assert !p.escalation().enabled()
            assert p.escalation().after() == Duration.ofMinutes(15)
            assert p.jobs().agenda().schedule() == "0 7 * * MON-FRI"
            assert p.jobs().weeklyReview().schedule() == "0 9 * * SAT"
            assert !p.jobs().weeklyReview().isEnabled()
        }
    }

    def "user beans win"() {
        given:
        ReminderFormatter custom = { n, ch -> "x" } as ReminderFormatter

        expect:
        withProviderAndChannels().withBean(ReminderFormatter, { custom }).run { ctx ->
            assert ctx.getBean(ReminderFormatter).is(custom)
        }
    }

    def "jaiclaw.reminders.enabled=false turns everything off"() {
        expect:
        withProviderAndChannels().withPropertyValues("jaiclaw.reminders.enabled=false").run { ctx ->
            assert ctx.getBeansOfType(ReminderDispatcher).isEmpty()
            assert ctx.getBeansOfType(ReminderSchedulingLifecycle).isEmpty()
            assert ctx.getBeansOfType(ReminderProperties).isEmpty()
        }
    }

    def "an invalid dispatch schedule fails startup"() {
        expect:
        withProviderAndChannels().withPropertyValues("jaiclaw.reminders.dispatch-schedule=every minute").run { ctx ->
            assert ctx.startupFailure != null
        }
    }
}
