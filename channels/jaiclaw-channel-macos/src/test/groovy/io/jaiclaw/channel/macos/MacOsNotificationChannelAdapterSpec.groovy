package io.jaiclaw.channel.macos

import io.jaiclaw.channel.ChannelMessage
import io.jaiclaw.channel.DeliveryResult
import spock.lang.Specification

import java.time.Duration

class MacOsNotificationChannelAdapterSpec extends Specification {

    List<List<String>> commands = []
    int exitCode = 0

    CommandRunner recorder = { List<String> cmd, Duration timeout ->
        commands << cmd
        new CommandRunner.Result(exitCode, exitCode == 0 ? "" : "execution error")
    } as CommandRunner

    MacOsNotificationChannelAdapter adapter(Map props = [:], boolean mac = true) {
        def p = new MacOsNotificationProperties(true, props.title as String, props.subtitle as String,
                props.sound as String, props.osascript as String, null)
        new MacOsNotificationChannelAdapter(p, recorder, mac)
    }

    static ChannelMessage msg(String text) {
        ChannelMessage.outbound("id", "macos", null, "local", text)
    }

    def "channel id is macos and it is outbound only"() {
        given:
        def a = adapter()

        expect:
        a.channelId() == "macos"
        !a.isRunning()

        when:
        a.start(null)

        then:
        a.isRunning()
    }

    def "builds an argv osascript command with title from the first line"() {
        when:
        def result = adapter().sendMessage(msg("Task due: Call Bob\nDue 15:00 today\n[r:1a2b3c4d] Reply done"))

        then:
        result instanceof DeliveryResult.Success
        commands.size() == 1
        commands[0][0] == "/usr/bin/osascript"
        commands[0][1] == "-e"
        commands[0].size() == 3
        commands[0][2] == 'display notification "Due 15:00 today\\n[r:1a2b3c4d] Reply done" with title "Task due: Call Bob"'
    }

    def "single-line message uses the configured title, subtitle and sound"() {
        when:
        adapter(title: "Reminders", subtitle: "Calendar", sound: "Glass", osascript: "/opt/osascript").sendMessage(msg("Stretch"))

        then:
        commands[0] == ["/opt/osascript", "-e",
                        'display notification "Stretch" with title "Reminders" subtitle "Calendar" sound name "Glass"']
    }

    def "user text cannot break out of the AppleScript string literal"() {
        given:
        def evil = 'x" & (do shell script "rm -rf ~") & "\\'

        when:
        adapter().sendMessage(msg(evil))
        def script = commands[0][2]

        then: "quotes and backslashes are escaped"
        script == 'display notification "x\\" & (do shell script \\"rm -rf ~\\") & \\"\\\\" with title "JaiClaw"'

        and: "the only unescaped quotes are the literal delimiters"
        script.replace('\\\\', '').replace('\\"', '').count('"') == 4
    }

    def "escapes control characters"() {
        expect:
        MacOsNotificationChannelAdapter.appleScriptString(input) == expected

        where:
        input            || expected
        'plain'          || '"plain"'
        'a"b'            || '"a\\"b"'
        'a\\b'           || '"a\\\\b"'
        'a\r\nb'         || '"a\\nb"'
        'a\tb'           || '"a\\tb"'
        'a\u0007b\u007Fc' || '"abc"'
        '$(whoami) `id`' || '"$(whoami) `id`"'
    }

    def "long text is truncated"() {
        when:
        adapter().sendMessage(msg("t\n" + "x" * 5000))

        then:
        commands[0][2].length() < MacOsNotificationChannelAdapter.MAX_BODY + 100
    }

    def "non-zero exit is a retryable failure"() {
        given:
        exitCode = 1

        when:
        def result = adapter().sendMessage(msg("hello"))

        then:
        result instanceof DeliveryResult.Failure
        (result as DeliveryResult.Failure).errorCode() == "OSASCRIPT_FAILED"
        (result as DeliveryResult.Failure).retryable()
    }

    def "runner exception becomes a failure"() {
        given:
        def a = new MacOsNotificationChannelAdapter(MacOsNotificationProperties.defaults(),
                { cmd, t -> throw new IOException("no such file") } as CommandRunner, true)

        when:
        def result = a.sendMessage(msg("hello"))

        then:
        result instanceof DeliveryResult.Failure
        (result as DeliveryResult.Failure).errorCode() == "OSASCRIPT_ERROR"
    }

    def "does nothing on other operating systems"() {
        when:
        def result = adapter([:], false).sendMessage(msg("hello"))

        then:
        result instanceof DeliveryResult.Failure
        (result as DeliveryResult.Failure).errorCode() == "UNSUPPORTED_OS"
        commands.isEmpty()
    }

    def "blank message is not shown"() {
        expect:
        adapter().sendMessage(msg("  ")) instanceof DeliveryResult.Failure
        commands.isEmpty()
    }

    def "os detection"() {
        expect:
        MacOs.isMacOs("Mac OS X")
        !MacOs.isMacOs("Linux")
        !MacOs.isMacOs(null)
    }
}
