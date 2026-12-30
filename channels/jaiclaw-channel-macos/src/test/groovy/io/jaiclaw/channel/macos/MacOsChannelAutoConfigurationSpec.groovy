package io.jaiclaw.channel.macos

import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import spock.lang.Requires
import spock.lang.Specification

class MacOsChannelAutoConfigurationSpec extends Specification {

    def runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(MacOsChannelAutoConfiguration))

    def "disabled by default"() {
        expect:
        runner.run { ctx -> assert ctx.getBeansOfType(MacOsNotificationChannelAdapter).isEmpty() }
    }

    @Requires({ os.macOs })
    def "enabled on macOS with properties bound"() {
        expect:
        runner.withPropertyValues("jaiclaw.channels.macos.enabled=true", "jaiclaw.channels.macos.sound=Glass")
                .run { ctx ->
                    assert ctx.getBean(MacOsNotificationChannelAdapter).channelId() == "macos"
                    assert ctx.getBean(MacOsNotificationProperties).sound() == "Glass"
                    assert ctx.getBean(MacOsNotificationProperties).title() == "JaiClaw"
                }
    }

    @Requires({ !os.macOs })
    def "not created on other operating systems even when enabled"() {
        expect:
        runner.withPropertyValues("jaiclaw.channels.macos.enabled=true")
                .run { ctx -> assert ctx.getBeansOfType(MacOsNotificationChannelAdapter).isEmpty() }
    }
}
