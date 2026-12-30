package io.jaiclaw.cron

import io.jaiclaw.core.model.CronJob
import io.jaiclaw.core.model.CronJobResult
import io.jaiclaw.core.ops.EmergencyStop
import io.jaiclaw.cron.delivery.CronDeliveryHandler
import spock.lang.Specification
import spock.lang.TempDir
import spock.util.concurrent.PollingConditions

import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

class CronServiceOneShotAndTaskSpec extends Specification {

    @TempDir
    Path tempDir

    JsonFileCronJobStore store
    List<String> agentPrompts = new CopyOnWriteArrayList<>()
    List<CronJobResult> delivered = new CopyOnWriteArrayList<>()
    CronService service
    PollingConditions poll = new PollingConditions(timeout: 5, delay: 0.05)

    def setup() {
        store = new JsonFileCronJobStore(tempDir.resolve("jobs.json"))
        def executor = new CronJobExecutor({ CronJob job -> agentPrompts << job.prompt(); "agent: " + job.prompt() })
        service = new CronService(store, executor, 2, 30, null,
                [{ CronJob job, CronJobResult r -> delivered << r } as CronDeliveryHandler])
    }

    def cleanup() {
        service.stop()
    }

    private static CronJob.Builder oneShot(String id, Instant runAt) {
        CronJob.builder().id(id).name("one-shot " + id).prompt("remind " + id).enabled(true).runAt(runAt)
    }

    // --- validation ---

    def "addJob rejects an invalid cron expression with a clear message"() {
        when:
        service.addJob(CronJob.builder().id("bad").name("Bad").schedule("0 7 * * MOON").enabled(true).build())

        then:
        def e = thrown(IllegalArgumentException)
        e.message.contains("Cron job 'Bad'")
        e.message.contains("invalid day-of-week value 'MOON'")
        store.size() == 0
    }

    def "addJob rejects a job with neither schedule nor runAt"() {
        when:
        service.addJob(CronJob.builder().id("none").name("None").prompt("x").enabled(true).build())

        then:
        def e = thrown(IllegalArgumentException)
        e.message.contains("needs a cron 'schedule' or a one-shot 'runAt'")
    }

    def "addJob rejects an invalid time zone"() {
        when:
        service.addJob(CronJob.builder().id("tz").name("TZ").schedule("0 9 * * *").timezone("Nowhere/City").enabled(true).build())

        then:
        thrown(IllegalArgumentException)
    }

    def "addJob accepts the full syntax that used to fail silently"() {
        when:
        def added = service.addJob(CronJob.builder().id("weekday").name("Weekdays").schedule("*/5 7-9 * JAN-DEC MON-FRI")
                .prompt("p").enabled(true).build())

        then:
        added.nextRunAt() != null
    }

    // --- one-shot ---

    def "a future one-shot is scheduled at runAt with a null schedule"() {
        given:
        def runAt = Instant.now().plus(Duration.ofHours(2))

        when:
        def added = service.addJob(oneShot("future", runAt).build())

        then:
        added.schedule() == null
        added.oneShot()
        added.nextRunAt() == runAt
        store.get("future").get().enabled()
    }

    def "a one-shot runs once, then is saved disabled with lastRunAt set"() {
        when:
        service.addJob(oneShot("os1", Instant.now().plusMillis(200)).build())

        then:
        poll.eventually {
            assert !store.get("os1").get().enabled()
        }
        def done = store.get("os1").get()
        done.lastRunAt() != null
        done.nextRunAt() == null
        agentPrompts == ["remind os1"]
        service.getHistory("os1").size() == 1
        delivered.size() == 1

        when: "time passes — it does not fire again"
        Thread.sleep(300)

        then:
        agentPrompts.size() == 1
    }

    def "a one-shot with removeOnComplete is deleted after it runs"() {
        when:
        service.addJob(oneShot("os2", Instant.now().plusMillis(100)).removeOnComplete(true).build())

        then:
        poll.eventually {
            assert store.get("os2").isEmpty()
        }
        agentPrompts == ["remind os2"]
        service.getHistory("os2").size() == 1
    }

    def "a missed one-shot inside the grace window runs immediately on start"() {
        given: "a job stored while the app was down, due 5 minutes ago"
        store.save(oneShot("missed", Instant.now().minus(Duration.ofMinutes(5))).build())

        when:
        service.start()

        then:
        poll.eventually {
            assert agentPrompts == ["remind missed"]
        }
        poll.eventually {
            assert !store.get("missed").get().enabled()
        }
    }

    def "a one-shot older than the grace window is disabled without running"() {
        given:
        service.setMissedRunGrace(Duration.ofMinutes(30))
        store.save(oneShot("stale", Instant.now().minus(Duration.ofHours(2))).build())

        when:
        service.start()
        Thread.sleep(200)

        then:
        agentPrompts.isEmpty()
        !store.get("stale").get().enabled()
        store.get("stale").get().lastRunAt() == null
    }

    def "a one-shot that comes due under ESTOP is retried, not dropped or spun"() {
        given:
        def estop = new EmergencyStop(tempDir.resolve("ESTOP"))
        estop.engage("maintenance")
        service.setEmergencyStop(estop)

        when:
        service.addJob(oneShot("held", Instant.now().plusMillis(50)).build())
        Thread.sleep(300)

        then:
        agentPrompts.isEmpty()
        store.get("held").get().enabled()
    }

    // --- task jobs ---

    def "a task job runs its code handler instead of the agent and is not persisted"() {
        given:
        def calls = new CopyOnWriteArrayList<String>()
        CronTask task = { CronJob job -> calls << job.id(); "dispatched 3 reminders" }

        when:
        def added = service.addTask(oneShot("dispatcher", Instant.now().plusMillis(100)).prompt(null).build(), task)

        then:
        added.nextRunAt() != null
        service.isTask("dispatcher")
        service.getJob("dispatcher").isPresent()
        service.listJobs()*.id().contains("dispatcher")
        store.size() == 0

        and:
        poll.eventually {
            assert calls == ["dispatcher"]
        }
        agentPrompts.isEmpty()
        poll.eventually {
            assert delivered.size() == 1
        }
        (delivered[0] as CronJobResult.Success).agentResponse() == "dispatched 3 reminders"
        poll.eventually {
            assert !service.getJob("dispatcher").get().enabled()
        }
    }

    def "a recurring task job can be run on demand and removed"() {
        given:
        def calls = new CopyOnWriteArrayList<String>()
        service.addTask(CronJob.builder().id("every-minute").name("Dispatcher").schedule("* * * * *").enabled(true).build(),
                { CronJob job -> calls << "run"; null } as CronTask)

        when:
        def result = service.runNow("every-minute")

        then:
        result instanceof CronJobResult.Success
        calls == ["run"]
        service.getHistory("every-minute").size() == 1

        when:
        def removed = service.removeJob("every-minute")

        then:
        removed
        !service.isTask("every-minute")
        service.getJob("every-minute").isEmpty()
    }

    def "a task that throws produces a Failure result"() {
        given:
        service.addTask(CronJob.builder().id("boom").name("Boom").schedule("0 0 1 1 *").enabled(true).build(),
                { CronJob job -> throw new IllegalStateException("backend down") } as CronTask)

        when:
        def result = service.runNow("boom")

        then:
        result instanceof CronJobResult.Failure
        (result as CronJobResult.Failure).error() == "backend down"
    }

    def "addTask requires a stable id"() {
        when:
        service.addTask(CronJob.builder().name("anon").schedule("* * * * *").build(), { "x" } as CronTask)

        then:
        thrown(IllegalArgumentException)
    }

    def "a stored job with no prompt and no task fails cleanly"() {
        given:
        service.addJob(CronJob.builder().id("empty").name("Empty").schedule("0 9 * * *").enabled(true).build())

        when:
        def result = service.runNow("empty")

        then:
        result instanceof CronJobResult.Failure
        agentPrompts.isEmpty()
    }

    // --- delivery handlers ---

    def "a failing delivery handler never breaks the run or the other handlers"() {
        given:
        def seen = new CopyOnWriteArrayList<String>()
        service.addDeliveryHandler({ CronJob j, CronJobResult r -> throw new RuntimeException("smtp down") } as CronDeliveryHandler)
        service.addDeliveryHandler({ CronJob j, CronJobResult r -> seen << j.id() } as CronDeliveryHandler)
        service.addJob(CronJob.builder().id("d1").name("D1").schedule("0 9 * * *").prompt("hi").enabled(true).build())

        when:
        def result = service.runNow("d1")

        then:
        result instanceof CronJobResult.Success
        delivered.size() == 1
        seen == ["d1"]
    }

    def "start and stop are idempotent"() {
        when:
        service.start()
        service.start()
        service.stop()
        service.stop()

        then:
        noExceptionThrown()
    }
}
