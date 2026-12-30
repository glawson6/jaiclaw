package io.jaiclaw.reminders

import io.jaiclaw.core.model.CronJob
import io.jaiclaw.cron.CronJobExecutor
import io.jaiclaw.cron.CronService
import io.jaiclaw.cron.JsonFileCronJobStore
import io.jaiclaw.reminders.autoconfigure.ReminderProperties
import io.jaiclaw.reminders.jobs.ReminderJobRegistrar
import io.jaiclaw.reminders.jobs.ReminderPrompts
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path
import java.time.Instant

class ReminderJobRegistrarSpec extends Specification {

    @TempDir
    Path tempDir

    List<CronService> services = []

    def cleanup() {
        services*.stop()
    }

    CronService cron() {
        def s = new CronService(new JsonFileCronJobStore(tempDir.resolve("jobs.json")),
                new CronJobExecutor({ CronJob job -> "NO_UPDATE" }), 1, 10)
        services << s
        s
    }

    static ReminderProperties.JobSpec on(Map m = [:]) {
        new ReminderProperties.JobSpec(true, m.schedule as String, m.timezone as String,
                m.channel as String, m.target as String, m.prompt as String)
    }

    static ReminderProperties props(Map jobs, Map more = [:]) {
        new ReminderProperties(null, "acme", null, null, null, more.channels ?: ["telegram"],
                [telegram: "42", email: "me@x.io"], "America/New_York", null, null, more.prefix as String, null,
                new ReminderProperties.Jobs("assistant", jobs.agenda as ReminderProperties.JobSpec,
                        jobs.followUp as ReminderProperties.JobSpec, jobs.weekly as ReminderProperties.JobSpec))
    }

    def "job defaults: schedules, prompts, disabled"() {
        given:
        def jobs = ReminderProperties.defaults().jobs()

        expect:
        jobs.agenda().schedule() == "0 7 * * MON-FRI"
        jobs.followUp().schedule() == "0 17 * * *"
        jobs.weeklyReview().schedule() == "0 18 * * SUN"
        [jobs.agenda(), jobs.followUp(), jobs.weeklyReview()].every { !it.isEnabled() && it.prompt().contains("NO_UPDATE") }
    }

    def "registers enabled jobs with delivery channel and target from the defaults"() {
        given:
        def cron = cron()
        def registrar = new ReminderJobRegistrar(props([agenda: on(), followUp: on(channel: "email"), weekly: null]))

        when:
        def jobs = registrar.register(cron)

        then:
        jobs*.id() == [ReminderJobRegistrar.AGENDA_ID, ReminderJobRegistrar.FOLLOW_UP_ID]
        def agenda = cron.getJob(ReminderJobRegistrar.AGENDA_ID).get()
        agenda.schedule() == "0 7 * * MON-FRI"
        agenda.timezone() == "America/New_York"
        agenda.agentId() == "assistant"
        agenda.deliveryChannel() == "telegram"
        agenda.deliveryTarget() == "42"
        agenda.nextRunAt() != null
        !cron.isTask(ReminderJobRegistrar.AGENDA_ID)
        def followUp = cron.getJob(ReminderJobRegistrar.FOLLOW_UP_ID).get()
        followUp.deliveryChannel() == "email"
        followUp.deliveryTarget() == "me@x.io"
        cron.getJob(ReminderJobRegistrar.WEEKLY_REVIEW_ID).isEmpty()
    }

    def "registration is idempotent across calls and restarts and keeps lastRunAt"() {
        given:
        def p = props([agenda: on(), followUp: on(), weekly: on()])
        def first = cron()
        new ReminderJobRegistrar(p).register(first)
        def lastRun = Instant.parse("2026-12-14T12:00:00Z")
        first.addJob(first.getJob(ReminderJobRegistrar.AGENDA_ID).get().withLastRunAt(lastRun))
        new ReminderJobRegistrar(p).register(first)

        expect:
        first.listJobs().size() == 3

        when: "the app restarts: a new CronService loads the same JSON store"
        first.stop()
        def second = cron()
        second.start()
        new ReminderJobRegistrar(p).register(second)

        then:
        second.listJobs().size() == 3
        second.listJobs()*.id().toSet() == [ReminderJobRegistrar.AGENDA_ID, ReminderJobRegistrar.FOLLOW_UP_ID,
                                            ReminderJobRegistrar.WEEKLY_REVIEW_ID].toSet()
        second.getJob(ReminderJobRegistrar.AGENDA_ID).get().lastRunAt() == lastRun
    }

    def "a job disabled in configuration is removed from the store"() {
        given:
        def cron = cron()
        new ReminderJobRegistrar(props([agenda: on(), followUp: on()])).register(cron)

        when:
        new ReminderJobRegistrar(props([agenda: on()])).register(cron)

        then:
        cron.listJobs()*.id() == [ReminderJobRegistrar.AGENDA_ID]
    }

    def "changed configuration replaces the stored job"() {
        given:
        def cron = cron()
        new ReminderJobRegistrar(props([agenda: on()])).register(cron)

        when:
        new ReminderJobRegistrar(props([agenda: on(schedule: "30 6 * * *", target: "999", timezone: "UTC")])).register(cron)

        then:
        def job = cron.getJob(ReminderJobRegistrar.AGENDA_ID).get()
        job.schedule() == "30 6 * * *"
        job.deliveryTarget() == "999"
        job.timezone() == "UTC"
        cron.listJobs().size() == 1
    }

    def "macos delivery gets the local target"() {
        given:
        def job = new ReminderJobRegistrar(props([:], [channels: ["macos"]])).build("x", "X", on())

        expect:
        job.deliveryChannel() == "macos"
        job.deliveryTarget() == "local"
    }

    def "an invalid schedule fails fast"() {
        when:
        new ReminderJobRegistrar(props([agenda: on(schedule: "every morning")])).register(cron())

        then:
        thrown(IllegalArgumentException)
    }

    def "prompts render the tool prefix and zone"() {
        given:
        def job = new ReminderJobRegistrar(props([:], [prefix: "calendar_"])).build("x", "X", on(prompt: ReminderPrompts.AGENDA))

        expect:
        job.prompt().contains("calendar_list_events")
        job.prompt().contains("calendar_list_open_tasks")
        !job.prompt().contains("{tool:")
        job.prompt().contains("America/New_York")
        job.prompt().contains("answer exactly NO_UPDATE")
    }

    def "render without prefix and with a custom prompt"() {
        expect:
        ReminderPrompts.render("Use {tool:list_events} in {zone}", "", "UTC") == "Use list_events in UTC"
        ReminderPrompts.render("Use {tool:list_events}", "cal\$_", "UTC") == "Use cal\$_list_events"
    }
}
