package io.jaiclaw.config

import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.ConfigurationPropertySource
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource
import spock.lang.Specification

/**
 * Binds a minimal channel config ({@code enabled} + credential only) through
 * Spring Boot's record binder and asserts every omitted property lands on the
 * same default as {@code *.DEFAULT} — not on the binder's 0 / null.
 */
class ChannelsPropertiesBindingSpec extends Specification {

    private static ChannelsProperties bind(Map<String, String> props) {
        Binder binder = new Binder([new MapConfigurationPropertySource(props)] as ConfigurationPropertySource[])
        return binder.bind("jaiclaw.channels", ChannelsProperties).get()
    }

    private static JaiClawProperties bindRoot(Map<String, String> props) {
        Binder binder = new Binder([new MapConfigurationPropertySource(props)] as ConfigurationPropertySource[])
        return binder.bind("jaiclaw", JaiClawProperties).get()
    }

    def "telegram with only enabled + bot-token gets working defaults"() {
        when:
        def t = bind([
                "jaiclaw.channels.telegram.enabled"  : "true",
                "jaiclaw.channels.telegram.bot-token": "123:abc",
        ]).telegram()

        then:
        t.enabled()
        t.botToken() == "123:abc"
        t.pollingTimeoutSeconds() == 30
        t.rateLimit() == 10
        t.httpClient() == "jdk"
        t.pollingStrategy() == "native"
        t.verifyWebhook()   // on by default since 2.0.0 (SEV-006)
        t.maskBotToken()
        t.webhookUrl() == null
        t.allowedUserIds().isEmpty()
        t.apiBaseUrl() == "https://api.telegram.org"
    }

    def "telegram api-base-url binds and has its trailing slash trimmed"() {
        when:
        def t = bindRoot([
                "jaiclaw.channels.telegram.enabled"     : "true",
                "jaiclaw.channels.telegram.bot-token"   : "t",
                "jaiclaw.channels.telegram.api-base-url": "http://127.0.0.1:1/",
                "jaiclaw.channels.telegram.rate-limit"  : "3",
        ]).channels().telegram()

        then: "the @ConstructorBinding canonical constructor is used, not the 11-arg overload"
        t.apiBaseUrl() == "http://127.0.0.1:1"
        t.rateLimit() == 3
    }

    def "the pre-apiBaseUrl 11-arg constructor still compiles and defaults the base URL"() {
        when:
        def t = new ChannelsProperties.TelegramProperties(true, "t", null, null, 0, false, null, false, 0, null, null, null)

        then:
        t.apiBaseUrl() == "https://api.telegram.org"
        t.pollingTimeoutSeconds() == 30
        t.rateLimit() == 10
    }

    def "telegram binds through the root JaiClawProperties too"() {
        when:
        def t = bindRoot([
                "jaiclaw.channels.telegram.enabled"  : "true",
                "jaiclaw.channels.telegram.bot-token": "123:abc",
        ]).channels().telegram()

        then:
        t.pollingTimeoutSeconds() == 30
        t.rateLimit() == 10
        t.httpClient() == "jdk"
    }

    def "explicit telegram values still win over the defaults"() {
        when:
        def t = bind([
                "jaiclaw.channels.telegram.enabled"                : "true",
                "jaiclaw.channels.telegram.bot-token"              : "t",
                "jaiclaw.channels.telegram.polling-timeout-seconds": "5",
                "jaiclaw.channels.telegram.rate-limit"             : "60",
                "jaiclaw.channels.telegram.http-client"            : "web-client",
                "jaiclaw.channels.telegram.polling-strategy"       : "camel",
                "jaiclaw.channels.telegram.mask-bot-token"         : "true",
        ]).telegram()

        then:
        t.pollingTimeoutSeconds() == 5
        t.rateLimit() == 60
        t.httpClient() == "web-client"
        t.pollingStrategy() == "camel"
        t.maskBotToken()
    }

    def "email with only enabled + credentials gets working defaults"() {
        when:
        def e = bind([
                "jaiclaw.channels.email.enabled" : "true",
                "jaiclaw.channels.email.username": "bot@example.test",
                "jaiclaw.channels.email.password": "app-password",
        ]).email()

        then:
        e.enabled()
        e.username() == "bot@example.test"
        e.password() == "app-password"
        e.provider() == "imap"
        e.imapPort() == 993
        e.smtpPort() == 587
        e.pollInterval() == 60
        e.allowedSenderIds().isEmpty()
    }

    def "sms, signal, matrix and google-chat minimal configs get their defaults"() {
        when:
        def c = bind([
                "jaiclaw.channels.sms.enabled"                : "true",
                "jaiclaw.channels.sms.auth-token"             : "tok",
                "jaiclaw.channels.signal.enabled"             : "true",
                "jaiclaw.channels.signal.phone-number"        : "+15550100",
                "jaiclaw.channels.matrix.enabled"             : "true",
                "jaiclaw.channels.matrix.access-token"        : "mx",
                "jaiclaw.channels.google-chat.enabled"        : "true",
                "jaiclaw.channels.google-chat.project-id"     : "proj",
        ])

        then:
        c.sms().webhookPath() == "/webhooks/sms"
        c.signal().mode() == "http-client"
        c.signal().pollIntervalSeconds() == 2
        c.signal().cliCommand() == "signal-cli"
        c.signal().tcpPort() == 7583
        c.matrix().syncTimeoutMs() == 30000
        c.googleChat().webhookPath() == "/webhooks/googlechat"
    }

    def "slack, discord, teams and line minimal configs bind (no numeric defaults to lose)"() {
        when:
        def c = bind([
                "jaiclaw.channels.slack.enabled"               : "true",
                "jaiclaw.channels.slack.bot-token"             : "xoxb",
                "jaiclaw.channels.discord.enabled"             : "true",
                "jaiclaw.channels.discord.bot-token"           : "d",
                "jaiclaw.channels.teams.enabled"               : "true",
                "jaiclaw.channels.teams.app-id"                : "a",
                "jaiclaw.channels.line.enabled"                : "true",
                "jaiclaw.channels.line.channel-access-token"   : "l",
        ])

        then:
        c.slack().enabled() && c.slack().botToken() == "xoxb"
        c.discord().enabled() && c.discord().botToken() == "d"
        c.teams().enabled() && c.teams().appId() == "a"
        c.line().enabled() && c.line().channelAccessToken() == "l"
    }

    def "builders that omit numeric fields produce the same defaults as DEFAULT"() {
        expect:
        ChannelsProperties.TelegramProperties.builder().enabled(true).botToken("t").build()
                .pollingTimeoutSeconds() == ChannelsProperties.TelegramProperties.DEFAULT.pollingTimeoutSeconds()
        ChannelsProperties.EmailProperties.builder().enabled(true).build().imapPort() == 993
        ChannelsProperties.EmailProperties.builder().enabled(true).build().provider() == "imap"
        ChannelsProperties.SignalProperties.builder().build().tcpPort() == 7583
    }

    def "omitted channels still resolve to DEFAULT"() {
        expect:
        bind(["jaiclaw.channels.telegram.enabled": "false"]).email() == ChannelsProperties.EmailProperties.DEFAULT
    }

    def "TelegramProperties pins binding with @ConstructorBinding on the canonical constructor"() {
        expect:
        ChannelsProperties.TelegramProperties.getConstructors().find {
            it.isAnnotationPresent(org.springframework.boot.context.properties.bind.ConstructorBinding)
        }?.parameterCount == ChannelsProperties.TelegramProperties.recordComponents.length
    }

    def "every other channel record keeps exactly one public constructor (Boot 4 record-binder rule)"() {
        expect:
        type.getConstructors().length == 1

        where:
        type << [ChannelsProperties.EmailProperties,
                 ChannelsProperties.SmsProperties, ChannelsProperties.SlackProperties,
                 ChannelsProperties.DiscordProperties, ChannelsProperties.SignalProperties,
                 ChannelsProperties.TeamsProperties, ChannelsProperties.LineProperties,
                 ChannelsProperties.MatrixProperties, ChannelsProperties.GoogleChatProperties]
    }
}
