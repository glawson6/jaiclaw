package io.jaiclaw.cronmanager

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.jaiclaw.core.model.CronJob
import io.jaiclaw.core.tool.ToolProfile
import io.jaiclaw.core.tool.ToolProfileHolder
import io.jaiclaw.cronmanager.model.CronJobDefinition
import io.jaiclaw.cronmanager.policy.JobToolProfilePolicy
import io.jaiclaw.cronmanager.policy.JobToolProfilePolicy.Reason
import org.slf4j.LoggerFactory
import spock.lang.Specification
import spock.lang.Unroll

import static io.jaiclaw.core.tool.ToolProfile.*

class JobToolProfilePolicySpec extends Specification {

    Logger policyLogger = (Logger) LoggerFactory.getLogger(JobToolProfilePolicy)
    ListAppender<ILoggingEvent> appender = new ListAppender<>()

    def setup() {
        appender.start()
        policyLogger.addAppender(appender)
    }

    def cleanup() {
        policyLogger.detachAppender(appender)
        ToolProfileHolder.clear()
    }

    private static CronJobDefinition job(String id, ToolProfile profile) {
        CronJob cronJob = CronJob.builder().id(id).name("Job " + id).agentId("default")
                .schedule("0 9 * * *").prompt("p").enabled(true).build()
        return new CronJobDefinition(cronJob, null, null, null, profile, [])
    }

    @Unroll
    def "requested #requested, caller #caller, ceiling #ceiling -> #effective (#reason)"() {
        expect:
        JobToolProfilePolicy.Decision decision = new JobToolProfilePolicy(ceiling).decide(requested, caller)
        decision.effective() == effective
        decision.reason() == reason
        decision.clamped() == (reason != Reason.NOT_CLAMPED)

        where:
        requested | caller    | ceiling   || effective | reason
        // default ceiling MESSAGING, unknown caller
        FULL      | null      | MESSAGING || MESSAGING | Reason.OPERATOR_CEILING
        CODING    | null      | MESSAGING || MESSAGING | Reason.OPERATOR_CEILING
        MESSAGING | null      | MESSAGING || MESSAGING | Reason.NOT_CLAMPED
        MINIMAL   | null      | MESSAGING || MINIMAL   | Reason.NOT_CLAMPED
        // caller below the ceiling wins
        FULL      | MINIMAL   | MESSAGING || MINIMAL   | Reason.CALLER_PROFILE
        MESSAGING | MINIMAL   | MESSAGING || MINIMAL   | Reason.CALLER_PROFILE
        MINIMAL   | NONE      | MESSAGING || NONE      | Reason.CALLER_PROFILE
        // caller equal to the ceiling: the caller is the more specific explanation
        FULL      | MESSAGING | MESSAGING || MESSAGING | Reason.CALLER_PROFILE
        // caller above the ceiling: the ceiling still caps
        FULL      | FULL      | MESSAGING || MESSAGING | Reason.OPERATOR_CEILING
        CODING    | FULL      | MESSAGING || MESSAGING | Reason.OPERATOR_CEILING
        // request within the caller's own profile
        MINIMAL   | FULL      | MESSAGING || MINIMAL   | Reason.NOT_CLAMPED
        // explicit FULL ceiling
        FULL      | null      | FULL      || FULL      | Reason.NOT_CLAMPED
        FULL      | FULL      | FULL      || FULL      | Reason.NOT_CLAMPED
        FULL      | CODING    | FULL      || CODING    | Reason.CALLER_PROFILE
        FULL      | MINIMAL   | FULL      || MINIMAL   | Reason.CALLER_PROFILE
        // a lower ceiling
        MESSAGING | FULL      | MINIMAL   || MINIMAL   | Reason.OPERATOR_CEILING
        MINIMAL   | null      | NONE      || NONE      | Reason.OPERATOR_CEILING
        // no request -> MINIMAL
        null      | null      | MESSAGING || MINIMAL   | Reason.NOT_CLAMPED
    }

    def "defaults() and a null ceiling both mean MESSAGING"() {
        expect:
        JobToolProfilePolicy.defaults().ceiling() == MESSAGING
        new JobToolProfilePolicy(null).ceiling() == MESSAGING
    }

    def "decideForCurrentCaller reads the request profile from ToolProfileHolder"() {
        given:
        ToolProfileHolder.set(MINIMAL)

        when:
        JobToolProfilePolicy.Decision decision = new JobToolProfilePolicy(FULL).decideForCurrentCaller(FULL)

        then:
        decision.effective() == MINIMAL
        decision.reason() == Reason.CALLER_PROFILE
        decision.capDescription() == "your own tool profile MINIMAL"
    }

    def "unknown caller (no ToolProfileHolder) is capped by the ceiling only"() {
        when:
        JobToolProfilePolicy.Decision decision = new JobToolProfilePolicy(CODING).decideForCurrentCaller(FULL)

        then:
        decision.callerProfile() == null
        decision.effective() == CODING
        decision.reason() == Reason.OPERATOR_CEILING
        decision.capDescription() == "the operator ceiling jaiclaw.cron.manager.max-tool-profile=CODING"
    }

    def "enforceOnCreate stores the effective profile and logs the clamp at INFO"() {
        when:
        CronJobDefinition result = JobToolProfilePolicy.defaults().enforceOnCreate(job("j1", FULL))

        then:
        result.toolProfile() == MESSAGING
        result.id() == "j1"
        appender.list.any {
            it.level == Level.INFO && it.formattedMessage.contains("jobId=j1") &&
                    it.formattedMessage.contains("requested=FULL") &&
                    it.formattedMessage.contains("effective=MESSAGING") &&
                    it.formattedMessage.contains("reason=OPERATOR_CEILING")
        }
    }

    def "enforceOnCreate returns the same definition when nothing is clamped"() {
        given:
        CronJobDefinition definition = job("j2", MINIMAL)

        expect:
        JobToolProfilePolicy.defaults().enforceOnCreate(definition).is(definition)
        appender.list.isEmpty()
    }

    def "enforceAtRunTime caps a stored FULL job at the ceiling and warns once per job id"() {
        given:
        JobToolProfilePolicy policy = JobToolProfilePolicy.defaults()

        when:
        ToolProfile first = policy.enforceAtRunTime(job("legacy", FULL))
        ToolProfile second = policy.enforceAtRunTime(job("legacy", FULL))
        ToolProfile other = policy.enforceAtRunTime(job("legacy-2", CODING))

        then:
        first == MESSAGING
        second == MESSAGING
        other == MESSAGING
        List<ILoggingEvent> warns = appender.list.findAll { it.level == Level.WARN }
        warns.size() == 2
        warns[0].formattedMessage.contains("legacy")
        warns[0].formattedMessage.contains("FULL")
        warns[1].formattedMessage.contains("legacy-2")
    }

    def "enforceAtRunTime ignores the caller profile on the thread"() {
        given:
        ToolProfileHolder.set(NONE)

        expect:
        new JobToolProfilePolicy(FULL).enforceAtRunTime(job("j3", CODING)) == CODING
    }

    def "enforceAtRunTime leaves a profile within the ceiling alone and does not warn"() {
        expect:
        JobToolProfilePolicy.defaults().enforceAtRunTime(job("j4", MINIMAL)) == MINIMAL
        appender.list.isEmpty()
    }

    @Unroll
    def "parse('#text') -> #expected"() {
        expect:
        JobToolProfilePolicy.parse(text) == Optional.ofNullable(expected)

        where:
        text           || expected
        null           || MINIMAL
        "  "           || MINIMAL
        "full"         || FULL
        "Messaging"    || MESSAGING
        "webhook-safe" || WEBHOOK_SAFE
        "ROOT"         || null
        "admin"        || null
    }

    def "validProfileNames lists every profile"() {
        expect:
        JobToolProfilePolicy.validProfileNames() == "NONE, MINIMAL, CODING, MESSAGING, WEBHOOK_SAFE, FULL"
    }
}
