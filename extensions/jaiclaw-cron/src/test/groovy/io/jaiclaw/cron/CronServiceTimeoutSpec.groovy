package io.jaiclaw.cron

import io.jaiclaw.core.model.CronJob
import io.jaiclaw.core.model.CronJobResult
import io.jaiclaw.cron.delivery.CronDeliveryHandler
import spock.lang.Specification
import spock.lang.TempDir
import spock.util.concurrent.PollingConditions

import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * {@code jobTimeoutSeconds} is enforced: an over-long run is interrupted, recorded as a
 * Failure, delivered, and the job is rescheduled — without stalling other jobs and without
 * the same job overlapping itself.
 */
class CronServiceTimeoutSpec extends Specification {

    @TempDir
    Path tempDir

    List<CronJobResult> delivered = new CopyOnWriteArrayList<>()
    PollingConditions poll = new PollingConditions(timeout: 10, delay: 0.05)
    CronService service

    private CronService newService(int maxConcurrent, int timeoutSeconds) {
        def store = new JsonFileCronJobStore(tempDir.resolve("jobs.json"))
        new CronService(store, new CronJobExecutor({ CronJob j -> "agent" }), maxConcurrent, timeoutSeconds, null,
                [{ CronJob job, CronJobResult r -> delivered << r } as CronDeliveryHandler])
    }

    def cleanup() {
        service?.stop()
    }

    private static CronJob oneShot(String id) {
        CronJob.builder().id(id).name("job " + id).enabled(true).runAt(Instant.now()).build()
    }

    def "a run that exceeds the timeout is interrupted and recorded as a Failure that is delivered"() {
        given:
        service = newService(2, 1)
        def interrupted = new CountDownLatch(1)
        CronTask sleeper = { CronJob j ->
            try {
                Thread.sleep(30_000)
                "finished"
            } catch (InterruptedException e) {
                interrupted.countDown()
                throw e
            }
        } as CronTask

        when:
        long t0 = System.nanoTime()
        service.addTask(oneShot("slow"), sleeper)

        then: "the failure is delivered after ~1s, not 30s"
        poll.eventually {
            assert delivered.size() == 1
        }
        TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - t0) < 5
        delivered[0] instanceof CronJobResult.Failure
        (delivered[0] as CronJobResult.Failure).error() == "timed out after 1s"
        (delivered[0] as CronJobResult.Failure).jobId() == "slow"
        service.getHistory("slow").size() == 1

        and: "the task's virtual thread was interrupted"
        interrupted.await(5, TimeUnit.SECONDS)

        and: "the one-shot followed its normal completion rule (disabled, not re-run)"
        poll.eventually {
            def job = service.getJob("slow").get()
            assert !job.enabled()
            assert job.lastRunAt() != null
        }
        !service.isRunning("slow")
    }

    def "runNow enforces the timeout too"() {
        given:
        service = newService(2, 1)
        service.addTask(CronJob.builder().id("manual").name("manual").schedule("0 0 1 1 *").enabled(true).build(),
                { CronJob j -> Thread.sleep(30_000); "never" } as CronTask)

        when:
        def r = service.runNow("manual")

        then:
        r instanceof CronJobResult.Failure
        (r as CronJobResult.Failure).error() == "timed out after 1s"
        delivered.size() == 1
    }

    def "a hung job that ignores the interrupt does not block other jobs"() {
        given: "a single scheduler thread, so a blocked thread would stall everything"
        service = newService(1, 1)
        def release = new CountDownLatch(1)
        CronTask stubborn = { CronJob j ->
            while (release.count > 0) {
                try { release.await() } catch (InterruptedException ignored) { /* ignore interrupts */ }
            }
            "late"
        } as CronTask
        def otherRan = new AtomicBoolean()

        when:
        service.addTask(oneShot("hung"), stubborn)
        Thread.sleep(100)
        service.addTask(oneShot("other"), { CronJob j -> otherRan.set(true); "ok" } as CronTask)

        then: "the hung run times out and the other job still runs"
        poll.eventually {
            assert otherRan.get()
            assert delivered.find { it instanceof CronJobResult.Failure && it.jobId() == "hung" }
            assert delivered.find { it instanceof CronJobResult.Success && it.agentResponse() == "ok" }
        }

        and: "the stubborn run is still alive in the background"
        service.isRunning("hung")

        when:
        release.countDown()

        then:
        poll.eventually { assert !service.isRunning("hung") }
    }

    def "the same job never overlaps itself while a timed-out run is still alive"() {
        given:
        service = newService(2, 1)
        def concurrent = new AtomicInteger()
        def maxConcurrent = new AtomicInteger()
        def starts = new AtomicInteger()
        def release = new CountDownLatch(1)
        CronTask stubborn = { CronJob j ->
            starts.incrementAndGet()
            maxConcurrent.accumulateAndGet(concurrent.incrementAndGet(), Math::max)
            try {
                while (release.count > 0) {
                    try { release.await() } catch (InterruptedException ignored) { }
                }
            } finally {
                concurrent.decrementAndGet()
            }
            "done"
        } as CronTask
        service.addTask(CronJob.builder().id("same").name("same").schedule("0 0 1 1 *").enabled(true).build(), stubborn)

        when: "the first run times out but keeps running, then the job is triggered again"
        def first = service.runNow("same")
        def second = service.runNow("same")

        then:
        (first as CronJobResult.Failure).error() == "timed out after 1s"
        (second as CronJobResult.Failure).error() == "Job is already running"
        starts.get() == 1
        maxConcurrent.get() == 1

        when: "the stuck run finally ends"
        release.countDown()
        poll.eventually { assert !service.isRunning("same") }
        def third = service.runNow("same")

        then: "the job runs again normally"
        third instanceof CronJobResult.Success
        starts.get() == 2
    }

    def "a recurring job keeps its schedule after a timeout"() {
        given:
        service = newService(2, 1)
        service.addTask(CronJob.builder().id("rec").name("rec").schedule("0 0 1 1 *").enabled(true).build(),
                { CronJob j -> Thread.sleep(30_000); "never" } as CronTask)

        when:
        service.runNow("rec")

        then:
        service.getJob("rec").get().enabled()
        service.getJob("rec").get().nextRunAt() != null
    }

    def "timeout <= 0 disables enforcement"() {
        given:
        service = newService(2, 0)

        when:
        def r = service.runNow("missing")
        service.addTask(CronJob.builder().id("quick").name("quick").schedule("0 0 1 1 *").enabled(true).build(),
                { CronJob j -> Thread.sleep(1200); "slow but fine" } as CronTask)
        def ok = service.runNow("quick")

        then:
        r instanceof CronJobResult.Failure
        ok instanceof CronJobResult.Success
        service.jobTimeoutSeconds == 0
    }
}
