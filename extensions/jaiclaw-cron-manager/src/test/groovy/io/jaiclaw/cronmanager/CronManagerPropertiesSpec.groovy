package io.jaiclaw.cronmanager

import io.jaiclaw.core.tool.ToolProfile
import io.jaiclaw.cronmanager.policy.JobToolProfilePolicy
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import spock.lang.Specification
import spock.lang.Unroll

class CronManagerPropertiesSpec extends Specification {

    ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CronManagerToolProfilePolicyAutoConfiguration))

    def "record default and defaults() are MESSAGING"() {
        expect:
        new CronManagerProperties(null).maxToolProfile() == ToolProfile.MESSAGING
        CronManagerProperties.defaults().maxToolProfile() == ToolProfile.MESSAGING
        CronManagerProperties.DEFAULT_MAX_TOOL_PROFILE == ToolProfile.MESSAGING
    }

    def "the record keeps exactly one public constructor"() {
        expect:
        CronManagerProperties.constructors.size() == 1
    }

    def "max-tool-profile defaults to MESSAGING when unset"() {
        expect:
        runner.withPropertyValues("jaiclaw.cron.manager.enabled=true").run { ctx ->
            assert ctx.getBean(CronManagerProperties).maxToolProfile() == ToolProfile.MESSAGING
            assert ctx.getBean(JobToolProfilePolicy).ceiling() == ToolProfile.MESSAGING
        }
    }

    @Unroll
    def "max-tool-profile=#value binds to #expected"() {
        expect:
        runner.withPropertyValues("jaiclaw.cron.manager.enabled=true",
                "jaiclaw.cron.manager.max-tool-profile=" + value).run { ctx ->
            assert ctx.getBean(CronManagerProperties).maxToolProfile() == expected
            assert ctx.getBean(JobToolProfilePolicy).ceiling() == expected
        }

        where:
        value     || expected
        "FULL"    || ToolProfile.FULL
        "coding"  || ToolProfile.CODING
        "minimal" || ToolProfile.MINIMAL
    }

    def "no policy bean when the cron manager is disabled"() {
        expect:
        runner.run { ctx ->
            assert !ctx.containsBean("jobToolProfilePolicy")
        }
    }
}
