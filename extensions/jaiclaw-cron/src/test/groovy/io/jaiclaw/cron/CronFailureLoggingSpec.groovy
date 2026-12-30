package io.jaiclaw.cron

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.jaiclaw.core.model.CronJob
import io.jaiclaw.core.model.CronJobResult
import org.slf4j.LoggerFactory
import spock.lang.Specification

/**
 * A task that keeps failing (e.g. a reminder dispatcher whose calendar server is down) must
 * not log a stack trace every tick: ERROR + trace once per breakage, then one WARN line.
 */
class CronFailureLoggingSpec extends Specification {

    Logger logger = (Logger) LoggerFactory.getLogger(CronJobExecutor)
    ListAppender<ILoggingEvent> appender = new ListAppender<>()
    Level previousLevel

    def setup() {
        previousLevel = logger.level
        logger.level = Level.INFO
        appender.start()
        logger.addAppender(appender)
    }

    def cleanup() {
        logger.detachAppender(appender)
        logger.level = previousLevel
    }

    CronJob job = CronJob.builder().id("reminders").name("Reminder dispatcher").schedule("* * * * *").enabled(true).build()
    CronJobExecutor executor = new CronJobExecutor({ CronJob j -> "agent" })

    static CronTask failing() {
        { CronJob j ->
            throw new IllegalStateException("dispatch failed",
                    new ConnectException("Connection refused: localhost/127.0.0.1:8080"))
        } as CronTask
    }

    static final CronTask OK = { CronJob j -> "ok" } as CronTask

    private List<ILoggingEvent> at(Level level) {
        appender.list.findAll { it.level == level }
    }

    def "first failure is an ERROR with the stack trace; repeats are a single WARN line"() {
        when:
        def r1 = executor.execute(job, failing())
        def r2 = executor.execute(job, failing())
        def r3 = executor.execute(job, failing())

        then: "the failure still carries the exception message"
        [r1, r2, r3].every { it instanceof CronJobResult.Failure && (it as CronJobResult.Failure).error() == "dispatch failed" }

        and: "exactly one ERROR, with the throwable attached"
        at(Level.ERROR).size() == 1
        at(Level.ERROR)[0].throwableProxy != null
        at(Level.ERROR)[0].formattedMessage.contains("reminders")

        and: "the two repeats are WARN lines without a stack trace, naming job id, name and root cause"
        at(Level.WARN).size() == 2
        at(Level.WARN).every { it.throwableProxy == null }
        at(Level.WARN)[0].formattedMessage.contains("id=reminders")
        at(Level.WARN)[0].formattedMessage.contains("Reminder dispatcher")
        at(Level.WARN)[0].formattedMessage.contains("ConnectException: Connection refused")

        and:
        executor.isFailing("reminders")
    }

    def "the stack trace of a repeat failure is logged at DEBUG"() {
        given:
        logger.level = Level.DEBUG

        when:
        executor.execute(job, failing())
        executor.execute(job, failing())

        then:
        at(Level.DEBUG).any { it.throwableProxy != null && it.formattedMessage.contains("reminders") }
        at(Level.WARN).size() == 1
    }

    def "a success re-arms the ERROR so a new breakage after recovery is visible"() {
        when:
        executor.execute(job, failing())
        executor.execute(job, failing())
        def ok = executor.execute(job, OK)
        executor.execute(job, failing())

        then:
        ok instanceof CronJobResult.Success
        at(Level.ERROR).size() == 2
        at(Level.WARN).size() == 1
        appender.list.any { it.level == Level.INFO && it.formattedMessage.contains("recovered") }
    }

    def "failure tracking is per job"() {
        given:
        def other = CronJob.builder().id("other").name("Other").schedule("* * * * *").enabled(true).build()

        when:
        executor.execute(job, failing())
        executor.execute(other, failing())

        then:
        at(Level.ERROR).size() == 2
        at(Level.WARN).isEmpty()
    }

    def "an exception without a message records the root cause in the Failure"() {
        when:
        def r = executor.execute(job, { CronJob j -> throw new RuntimeException((String) null, new ConnectException("refused")) } as CronTask)

        then:
        (r as CronJobResult.Failure).error() == "ConnectException: refused"
    }
}
